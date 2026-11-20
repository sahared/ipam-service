package com.sahared.ipam.cidr;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

/**
 * An IPv4 CIDR block ({@code network/prefixLength}) with host bits cleared.
 *
 * <p>All arithmetic uses unsigned 32-bit address semantics. This type is the pure
 * math foundation for later gap-walking and buddy allocation — no I/O.
 */
public final class Ipv4Cidr implements Comparable<Ipv4Cidr> {

    private final Ipv4Address network;
    private final int prefixLength;

    private Ipv4Cidr(Ipv4Address network, int prefixLength) {
        this.network = network;
        this.prefixLength = prefixLength;
    }

    /**
     * Parses a CIDR string such as {@code 10.0.0.0/8}.
     *
     * @throws InvalidCidrException if the string is malformed, the prefix is out of
     *     range, or the address has host bits set for the given prefix
     */
    public static Ipv4Cidr parse(String cidr) {
        Objects.requireNonNull(cidr, "cidr");
        String trimmed = cidr.trim();
        int slash = trimmed.indexOf('/');
        if (slash < 0) {
            throw new InvalidCidrException("CIDR must contain '/': " + cidr);
        }
        if (trimmed.indexOf('/', slash + 1) >= 0) {
            throw new InvalidCidrException("CIDR must contain exactly one '/': " + cidr);
        }
        String addressPart = trimmed.substring(0, slash);
        String prefixPart = trimmed.substring(slash + 1);
        if (prefixPart.isEmpty()) {
            throw new InvalidCidrException("Missing prefix length in: " + cidr);
        }
        int prefix;
        try {
            prefix = Integer.parseInt(prefixPart);
        } catch (NumberFormatException e) {
            throw new InvalidCidrException("Invalid prefix length in: " + cidr, e);
        }
        Ipv4Address address = Ipv4Address.parse(addressPart);
        return of(address, prefix);
    }

    /**
     * Creates a CIDR from a network address and prefix length.
     *
     * @throws InvalidCidrException if the prefix is not in {@code [0, 32]} or the
     *     address has host bits set
     */
    public static Ipv4Cidr of(Ipv4Address address, int prefixLength) {
        Objects.requireNonNull(address, "address");
        validatePrefixLength(prefixLength);
        int mask = prefixMask(prefixLength);
        int networkBits = address.toUint() & mask;
        if (networkBits != address.toUint()) {
            throw new InvalidCidrException(
                    "Host bits set for prefix /" + prefixLength + ": " + address
                            + " (network would be "
                            + Ipv4Address.ofUint(networkBits) + "/" + prefixLength + ")");
        }
        return new Ipv4Cidr(address, prefixLength);
    }

    /** Creates a CIDR after clearing any host bits (like Postgres {@code set_masklen} network). */
    public static Ipv4Cidr networkOf(Ipv4Address address, int prefixLength) {
        Objects.requireNonNull(address, "address");
        validatePrefixLength(prefixLength);
        int networkBits = address.toUint() & prefixMask(prefixLength);
        return new Ipv4Cidr(Ipv4Address.ofUint(networkBits), prefixLength);
    }

    public Ipv4Address networkAddress() {
        return network;
    }

    public int prefixLength() {
        return prefixLength;
    }

    /** Inclusive last address in this block ({@code network | ~mask}). */
    public Ipv4Address broadcastAddress() {
        return Ipv4Address.ofUint(network.toUint() | ~prefixMask(prefixLength));
    }

    /**
     * Number of addresses in this block ({@code 2^(32-prefix)}).
     * For {@code /0} this is {@code 2^32} ({@code 4294967296}).
     */
    public long addressCount() {
        return 1L << (32 - prefixLength);
    }

    /** Netmask as an IPv4 address (e.g. {@code /24} → {@code 255.255.255.0}). */
    public Ipv4Address netmask() {
        return Ipv4Address.ofUint(prefixMask(prefixLength));
    }

    /** Host-bit mask ({@code ~netmask}). */
    public int hostMaskBits() {
        return ~prefixMask(prefixLength);
    }

    /** Whether {@code other} lies entirely inside this CIDR. */
    public boolean contains(Ipv4Cidr other) {
        Objects.requireNonNull(other, "other");
        return contains(other.network)
                && contains(other.broadcastAddress());
    }

    /** Whether this CIDR contains the given host address. */
    public boolean contains(Ipv4Address address) {
        Objects.requireNonNull(address, "address");
        int bits = address.toUint();
        int mask = prefixMask(prefixLength);
        return (bits & mask) == network.toUint();
    }

    /**
     * Whether the two blocks share any address (including equal or nested blocks).
     * Equivalent to Postgres {@code &&} for {@code cidr}.
     */
    public boolean overlaps(Ipv4Cidr other) {
        Objects.requireNonNull(other, "other");
        return !(broadcastAddress().isLessThan(other.network)
                || other.broadcastAddress().isLessThan(network));
    }

    /**
     * Whether this block's network is aligned for {@code childPrefixLength}
     * (i.e. starts on a multiple of {@code 2^(32-childPrefixLength)}).
     * Always true when {@code childPrefixLength >= this.prefixLength} for a
     * correctly constructed CIDR; useful when checking a candidate start.
     */
    public boolean isAlignedFor(int childPrefixLength) {
        validatePrefixLength(childPrefixLength);
        return isAddressAligned(network, childPrefixLength);
    }

    /** Whether {@code address} is a valid network start for the given prefix. */
    public static boolean isAddressAligned(Ipv4Address address, int prefixLength) {
        Objects.requireNonNull(address, "address");
        validatePrefixLength(prefixLength);
        return (address.toUint() & ~prefixMask(prefixLength)) == 0;
    }

    /**
     * First (lowest) aligned child block of {@code childPrefixLength} that fits
     * entirely inside this parent, if any.
     *
     * @throws InvalidCidrException if {@code childPrefixLength < this.prefixLength}
     */
    public Optional<Ipv4Cidr> firstAlignedChild(int childPrefixLength) {
        requireChildPrefix(childPrefixLength);
        if (childPrefixLength == prefixLength) {
            return Optional.of(this);
        }
        long blockSize = 1L << (32 - childPrefixLength);
        long start = ceilAlignedUnsigned(network.toUnsignedLong(), blockSize);
        long endExclusive = network.toUnsignedLong() + addressCount();
        if (start + blockSize > endExclusive) {
            return Optional.empty();
        }
        // start is always <= 0xFFFFFFFF when it fits inside a valid parent
        return Optional.of(of(Ipv4Address.ofUnsignedLong(start), childPrefixLength));
    }

    /**
     * Next aligned block of the same prefix length after {@code this}, still
     * inside {@code parent}, if any. Useful when walking successive candidates.
     */
    public Optional<Ipv4Cidr> nextAlignedBlockInside(Ipv4Cidr parent) {
        Objects.requireNonNull(parent, "parent");
        if (!parent.contains(this)) {
            throw new IllegalArgumentException(
                    this + " is not contained in parent " + parent);
        }
        long blockSize = addressCount();
        long nextStart = network.toUnsignedLong() + blockSize;
        long parentEndExclusive = parent.network.toUnsignedLong() + parent.addressCount();
        if (nextStart >= parentEndExclusive || nextStart + blockSize > parentEndExclusive) {
            return Optional.empty();
        }
        return Optional.of(of(Ipv4Address.ofUnsignedLong(nextStart), prefixLength));
    }

    /**
     * Splits this block into two equal buddy halves ({@code /n} → two {@code /(n+1)}).
     *
     * @throws InvalidCidrException if this is a {@code /32} (cannot split)
     */
    public BuddyPair split() {
        if (prefixLength >= 32) {
            throw new InvalidCidrException("Cannot split a /32: " + this);
        }
        int childPrefix = prefixLength + 1;
        Ipv4Cidr lower = of(network, childPrefix);
        Ipv4Cidr upper = of(Ipv4Address.ofUnsignedLong(
                network.toUnsignedLong() + lower.addressCount()), childPrefix);
        return new BuddyPair(lower, upper);
    }

    /**
     * The other half of this block's parent (XOR of network with block size).
     * For example {@code 10.0.0.0/25}.buddy() → {@code 10.0.0.128/25}.
     */
    public Ipv4Cidr buddy() {
        long size = addressCount();
        long buddyStart = network.toUnsignedLong() ^ size;
        return of(Ipv4Address.ofUnsignedLong(buddyStart), prefixLength);
    }

    /** Whether {@code other} is the binary buddy of this block (same size, adjacent pair). */
    public boolean isBuddyOf(Ipv4Cidr other) {
        Objects.requireNonNull(other, "other");
        return prefixLength == other.prefixLength && buddy().equals(other);
    }

    /**
     * Parent block covering this CIDR and its buddy ({@code /n} → {@code /(n-1)}).
     *
     * @throws InvalidCidrException if this is a {@code /0}
     */
    public Ipv4Cidr parent() {
        if (prefixLength <= 0) {
            throw new InvalidCidrException("Cannot take parent of /0: " + this);
        }
        return networkOf(network, prefixLength - 1);
    }

    /**
     * If {@code other} is this block's buddy, returns the merged parent; otherwise empty.
     */
    public Optional<Ipv4Cidr> tryMergeWithBuddy(Ipv4Cidr other) {
        Objects.requireNonNull(other, "other");
        if (!isBuddyOf(other) || prefixLength == 0) {
            return Optional.empty();
        }
        return Optional.of(parent());
    }

    /**
     * Enumerates every aligned child block of {@code childPrefixLength} inside this parent,
     * in ascending address order. Suitable as the candidate stream for first-fit gap walking
     * once occupied ranges are filtered by the caller.
     *
     * @throws InvalidCidrException if {@code childPrefixLength < this.prefixLength}
     */
    public Stream<Ipv4Cidr> alignedChildren(int childPrefixLength) {
        return StreamSupport.stream(alignedChildrenIterable(childPrefixLength).spliterator(), false);
    }

    /** Iterable view of {@link #alignedChildren(int)}. */
    public Iterable<Ipv4Cidr> alignedChildrenIterable(int childPrefixLength) {
        requireChildPrefix(childPrefixLength);
        long blockSize = 1L << (32 - childPrefixLength);
        long start = network.toUnsignedLong();
        long endExclusive = start + addressCount();
        long count = addressCount() / blockSize;
        return () -> new AlignedBlockIterator(start, blockSize, count, childPrefixLength, endExclusive);
    }

    /**
     * Collects aligned children into a list. Prefer {@link #alignedChildren(int)} for large parents
     * (e.g. {@code /8} with {@code /32} children).
     */
    public List<Ipv4Cidr> listAlignedChildren(int childPrefixLength) {
        List<Ipv4Cidr> result = new ArrayList<>();
        for (Ipv4Cidr child : alignedChildrenIterable(childPrefixLength)) {
            result.add(child);
        }
        return result;
    }

    /**
     * Smallest address &gt;= {@code address} that is aligned for {@code prefixLength},
     * or empty if alignment would overflow past {@code 255.255.255.255}.
     */
    public static Optional<Ipv4Address> ceilAligned(Ipv4Address address, int prefixLength) {
        Objects.requireNonNull(address, "address");
        validatePrefixLength(prefixLength);
        long blockSize = 1L << (32 - prefixLength);
        long aligned = ceilAlignedUnsigned(address.toUnsignedLong(), blockSize);
        if (aligned > 0xFFFF_FFFFL) {
            return Optional.empty();
        }
        return Optional.of(Ipv4Address.ofUnsignedLong(aligned));
    }

    /**
     * Largest address &lt;= {@code address} that is aligned for {@code prefixLength}.
     */
    public static Ipv4Address floorAligned(Ipv4Address address, int prefixLength) {
        Objects.requireNonNull(address, "address");
        validatePrefixLength(prefixLength);
        int bits = address.toUint() & prefixMask(prefixLength);
        return Ipv4Address.ofUint(bits);
    }

    /**
     * First aligned block of {@code prefixLength} that fits entirely inside the half-open
     * address range {@code [rangeStart, rangeEndExclusive)}. Empty if none fits.
     *
     * <p>This is the primitive used by gap-walking allocators: each free gap becomes a
     * half-open range, and this method returns the first candidate (or empty).
     */
    public static Optional<Ipv4Cidr> firstAlignedBlockInRange(
            Ipv4Address rangeStart,
            Ipv4Address rangeEndExclusive,
            int prefixLength) {
        Objects.requireNonNull(rangeStart, "rangeStart");
        Objects.requireNonNull(rangeEndExclusive, "rangeEndExclusive");
        validatePrefixLength(prefixLength);
        if (rangeEndExclusive.isLessThanOrEqual(rangeStart)) {
            return Optional.empty();
        }
        long blockSize = 1L << (32 - prefixLength);
        long start = ceilAlignedUnsigned(rangeStart.toUnsignedLong(), blockSize);
        long endExclusive = rangeEndExclusive.toUnsignedLong();
        if (start >= endExclusive || start + blockSize > endExclusive) {
            return Optional.empty();
        }
        return Optional.of(of(Ipv4Address.ofUnsignedLong(start), prefixLength));
    }

    /**
     * Enumerates every aligned block of {@code prefixLength} that fits in
     * {@code [rangeStart, rangeEndExclusive)}.
     */
    public static Stream<Ipv4Cidr> alignedBlocksInRange(
            Ipv4Address rangeStart,
            Ipv4Address rangeEndExclusive,
            int prefixLength) {
        Optional<Ipv4Cidr> first =
                firstAlignedBlockInRange(rangeStart, rangeEndExclusive, prefixLength);
        if (first.isEmpty()) {
            return Stream.empty();
        }
        long blockSize = 1L << (32 - prefixLength);
        long start = first.get().network.toUnsignedLong();
        long endExclusive = rangeEndExclusive.toUnsignedLong();
        long available = endExclusive - start;
        long count = available / blockSize;
        return StreamSupport.stream(
                ((Iterable<Ipv4Cidr>) () -> new AlignedBlockIterator(
                        start, blockSize, count, prefixLength, endExclusive))
                        .spliterator(),
                false);
    }

    private void requireChildPrefix(int childPrefixLength) {
        validatePrefixLength(childPrefixLength);
        if (childPrefixLength < prefixLength) {
            throw new InvalidCidrException(
                    "Child prefix /" + childPrefixLength
                            + " is shorter than parent /" + prefixLength);
        }
    }

    private static void validatePrefixLength(int prefixLength) {
        if (prefixLength < 0 || prefixLength > 32) {
            throw new InvalidCidrException(
                    "Prefix length must be in [0, 32], got: " + prefixLength);
        }
    }

    /**
     * Netmask bits for a prefix. {@code /0} → {@code 0}; {@code /32} → {@code 0xFFFFFFFF}.
     * Uses unsigned-friendly construction to avoid Java's signed {@code << 32} pitfall.
     */
    static int prefixMask(int prefixLength) {
        if (prefixLength == 0) {
            return 0;
        }
        return (int) (0xFFFF_FFFFL << (32 - prefixLength));
    }

    /** Rounds {@code value} up to the next multiple of {@code blockSize} (power of two). */
    static long ceilAlignedUnsigned(long value, long blockSize) {
        if (blockSize <= 0L || (blockSize & (blockSize - 1L)) != 0L) {
            throw new IllegalArgumentException("blockSize must be a power of two: " + blockSize);
        }
        if (value < 0L) {
            throw new IllegalArgumentException("value must be non-negative: " + value);
        }
        long mask = blockSize - 1L;
        if ((value & mask) == 0L) {
            return value;
        }
        // Careful near the top of the address space: addition may exceed 2^32.
        return (value + mask) & ~mask;
    }

    @Override
    public int compareTo(Ipv4Cidr other) {
        int byNetwork = network.compareTo(other.network);
        if (byNetwork != 0) {
            return byNetwork;
        }
        return Integer.compare(prefixLength, other.prefixLength);
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof Ipv4Cidr other)) {
            return false;
        }
        return prefixLength == other.prefixLength && network.equals(other.network);
    }

    @Override
    public int hashCode() {
        return 31 * network.hashCode() + prefixLength;
    }

    @Override
    public String toString() {
        return network + "/" + prefixLength;
    }

    /** Lower and upper halves from {@link #split()}. */
    public record BuddyPair(Ipv4Cidr lower, Ipv4Cidr upper) {
        public BuddyPair {
            Objects.requireNonNull(lower, "lower");
            Objects.requireNonNull(upper, "upper");
        }
    }

    private static final class AlignedBlockIterator implements Iterator<Ipv4Cidr> {
        private long nextStart;
        private long remaining;
        private final long blockSize;
        private final int prefixLength;
        private final long endExclusive;

        AlignedBlockIterator(
                long start,
                long blockSize,
                long count,
                int prefixLength,
                long endExclusive) {
            this.nextStart = start;
            this.remaining = count;
            this.blockSize = blockSize;
            this.prefixLength = prefixLength;
            this.endExclusive = endExclusive;
        }

        @Override
        public boolean hasNext() {
            return remaining > 0L
                    && nextStart < endExclusive
                    && nextStart + blockSize <= endExclusive;
        }

        @Override
        public Ipv4Cidr next() {
            if (!hasNext()) {
                throw new NoSuchElementException();
            }
            Ipv4Cidr block = of(Ipv4Address.ofUnsignedLong(nextStart), prefixLength);
            nextStart += blockSize;
            remaining--;
            return block;
        }
    }
}
