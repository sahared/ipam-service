package com.sahared.ipam.cidr;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

/**
 * An IPv6 CIDR block ({@code network/prefixLength}) with host bits cleared.
 *
 * <p>All arithmetic uses unsigned 128-bit {@link BigInteger} semantics. Address
 * counts for wide prefixes (e.g. {@code /64} → {@code 2^64}) do not fit in
 * {@code long}; callers must use {@link #addressCount()} and must never
 * materialize huge child lists (prefer {@link #alignedChildren(int)} streams /
 * first-fit / buddy, which work by prefix math).
 */
public final class Ipv6Cidr implements Comparable<Ipv6Cidr> {

    private static final int MAX_LIST_CHILDREN = 1_000_000;

    private final Ipv6Address network;
    private final int prefixLength;

    private Ipv6Cidr(Ipv6Address network, int prefixLength) {
        this.network = network;
        this.prefixLength = prefixLength;
    }

    /**
     * Parses a CIDR string such as {@code 2001:db8::/32}.
     *
     * @throws InvalidCidrException if the string is malformed, the prefix is out of
     *     range, or the address has host bits set for the given prefix
     */
    public static Ipv6Cidr parse(String cidr) {
        Objects.requireNonNull(cidr, "cidr");
        String trimmed = cidr.trim();
        int slash = trimmed.lastIndexOf('/');
        if (slash < 0) {
            throw new InvalidCidrException("CIDR must contain '/': " + cidr);
        }
        if (trimmed.indexOf('/') != slash) {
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
        Ipv6Address address = Ipv6Address.parse(addressPart);
        return of(address, prefix);
    }

    /**
     * Creates a CIDR from a network address and prefix length.
     *
     * @throws InvalidCidrException if the prefix is not in {@code [0, 128]} or the
     *     address has host bits set
     */
    public static Ipv6Cidr of(Ipv6Address address, int prefixLength) {
        Objects.requireNonNull(address, "address");
        validatePrefixLength(prefixLength);
        BigInteger mask = prefixMask(prefixLength);
        BigInteger networkBits = address.toBigInteger().and(mask);
        if (!networkBits.equals(address.toBigInteger())) {
            throw new InvalidCidrException(
                    "Host bits set for prefix /" + prefixLength + ": " + address
                            + " (network would be "
                            + Ipv6Address.ofBigInteger(networkBits) + "/" + prefixLength + ")");
        }
        return new Ipv6Cidr(address, prefixLength);
    }

    /** Creates a CIDR after clearing any host bits. */
    public static Ipv6Cidr networkOf(Ipv6Address address, int prefixLength) {
        Objects.requireNonNull(address, "address");
        validatePrefixLength(prefixLength);
        BigInteger networkBits = address.toBigInteger().and(prefixMask(prefixLength));
        return new Ipv6Cidr(Ipv6Address.ofBigInteger(networkBits), prefixLength);
    }

    public Ipv6Address networkAddress() {
        return network;
    }

    public int prefixLength() {
        return prefixLength;
    }

    public IpFamily family() {
        return IpFamily.IPV6;
    }

    /** Inclusive last address in this block ({@code network | ~mask}). */
    public Ipv6Address broadcastAddress() {
        BigInteger hostMask = prefixMask(prefixLength).not().and(Ipv6Address.MAX_VALUE);
        return Ipv6Address.ofBigInteger(network.toBigInteger().or(hostMask));
    }

    /**
     * Number of addresses in this block ({@code 2^(128-prefix)}).
     * For {@code /0} this is {@code 2^128}; for {@code /64} this is {@code 2^64}.
     */
    public BigInteger addressCount() {
        return BigInteger.ONE.shiftLeft(128 - prefixLength);
    }

    /** Whether {@code other} lies entirely inside this CIDR. */
    public boolean contains(Ipv6Cidr other) {
        Objects.requireNonNull(other, "other");
        return contains(other.network) && contains(other.broadcastAddress());
    }

    /** Whether this CIDR contains the given host address. */
    public boolean contains(Ipv6Address address) {
        Objects.requireNonNull(address, "address");
        BigInteger mask = prefixMask(prefixLength);
        return address.toBigInteger().and(mask).equals(network.toBigInteger());
    }

    /**
     * Whether the two blocks share any address (including equal or nested blocks).
     * Equivalent to Postgres {@code &&} for {@code cidr}.
     */
    public boolean overlaps(Ipv6Cidr other) {
        Objects.requireNonNull(other, "other");
        return !(broadcastAddress().isLessThan(other.network)
                || other.broadcastAddress().isLessThan(network));
    }

    public boolean isAlignedFor(int childPrefixLength) {
        validatePrefixLength(childPrefixLength);
        return isAddressAligned(network, childPrefixLength);
    }

    public static boolean isAddressAligned(Ipv6Address address, int prefixLength) {
        Objects.requireNonNull(address, "address");
        validatePrefixLength(prefixLength);
        BigInteger hostMask = prefixMask(prefixLength).not().and(Ipv6Address.MAX_VALUE);
        return address.toBigInteger().and(hostMask).equals(BigInteger.ZERO);
    }

    /**
     * First (lowest) aligned child block of {@code childPrefixLength} that fits
     * entirely inside this parent, if any.
     */
    public Optional<Ipv6Cidr> firstAlignedChild(int childPrefixLength) {
        requireChildPrefix(childPrefixLength);
        if (childPrefixLength == prefixLength) {
            return Optional.of(this);
        }
        BigInteger blockSize = BigInteger.ONE.shiftLeft(128 - childPrefixLength);
        BigInteger start = ceilAligned(network.toBigInteger(), blockSize);
        BigInteger endExclusive = network.toBigInteger().add(addressCount());
        if (start.add(blockSize).compareTo(endExclusive) > 0) {
            return Optional.empty();
        }
        return Optional.of(of(Ipv6Address.ofBigInteger(start), childPrefixLength));
    }

    /**
     * Next aligned block of the same prefix length after {@code this}, still
     * inside {@code parent}, if any.
     */
    public Optional<Ipv6Cidr> nextAlignedBlockInside(Ipv6Cidr parent) {
        Objects.requireNonNull(parent, "parent");
        if (!parent.contains(this)) {
            throw new IllegalArgumentException(
                    this + " is not contained in parent " + parent);
        }
        BigInteger blockSize = addressCount();
        BigInteger nextStart = network.toBigInteger().add(blockSize);
        BigInteger parentEndExclusive =
                parent.network.toBigInteger().add(parent.addressCount());
        if (nextStart.compareTo(parentEndExclusive) >= 0
                || nextStart.add(blockSize).compareTo(parentEndExclusive) > 0) {
            return Optional.empty();
        }
        return Optional.of(of(Ipv6Address.ofBigInteger(nextStart), prefixLength));
    }

    /**
     * Splits this block into two equal buddy halves ({@code /n} → two {@code /(n+1)}).
     *
     * @throws InvalidCidrException if this is a {@code /128} (cannot split)
     */
    public BuddyPair split() {
        if (prefixLength >= 128) {
            throw new InvalidCidrException("Cannot split a /128: " + this);
        }
        int childPrefix = prefixLength + 1;
        Ipv6Cidr lower = of(network, childPrefix);
        Ipv6Cidr upper = of(
                Ipv6Address.ofBigInteger(network.toBigInteger().add(lower.addressCount())),
                childPrefix);
        return new BuddyPair(lower, upper);
    }

    /**
     * The other half of this block's parent (XOR of network with block size).
     */
    public Ipv6Cidr buddy() {
        BigInteger size = addressCount();
        BigInteger buddyStart = network.toBigInteger().xor(size);
        return of(Ipv6Address.ofBigInteger(buddyStart), prefixLength);
    }

    public boolean isBuddyOf(Ipv6Cidr other) {
        Objects.requireNonNull(other, "other");
        return prefixLength == other.prefixLength && buddy().equals(other);
    }

    /**
     * Parent block covering this CIDR and its buddy ({@code /n} → {@code /(n-1)}).
     *
     * @throws InvalidCidrException if this is a {@code /0}
     */
    public Ipv6Cidr parent() {
        if (prefixLength <= 0) {
            throw new InvalidCidrException("Cannot take parent of /0: " + this);
        }
        return networkOf(network, prefixLength - 1);
    }

    public Optional<Ipv6Cidr> tryMergeWithBuddy(Ipv6Cidr other) {
        Objects.requireNonNull(other, "other");
        if (!isBuddyOf(other) || prefixLength == 0) {
            return Optional.empty();
        }
        return Optional.of(parent());
    }

    /**
     * Lazy stream of every aligned child of {@code childPrefixLength}. Safe for
     * huge parents — does not materialize {@code 2^(child-parent)} entries.
     */
    public Stream<Ipv6Cidr> alignedChildren(int childPrefixLength) {
        return StreamSupport.stream(alignedChildrenIterable(childPrefixLength).spliterator(), false);
    }

    public Iterable<Ipv6Cidr> alignedChildrenIterable(int childPrefixLength) {
        requireChildPrefix(childPrefixLength);
        BigInteger blockSize = BigInteger.ONE.shiftLeft(128 - childPrefixLength);
        BigInteger start = network.toBigInteger();
        BigInteger endExclusive = start.add(addressCount());
        return () -> new AlignedBlockIterator(start, blockSize, childPrefixLength, endExclusive);
    }

    /**
     * Collects aligned children into a list. Refuses when the child count would
     * exceed {@value #MAX_LIST_CHILDREN} (never materialize {@code 2^64} /64s from a /0).
     */
    public List<Ipv6Cidr> listAlignedChildren(int childPrefixLength) {
        requireChildPrefix(childPrefixLength);
        BigInteger childCount = addressCount()
                .shiftRight(128 - childPrefixLength);
        if (childCount.compareTo(BigInteger.valueOf(MAX_LIST_CHILDREN)) > 0) {
            throw new InvalidCidrException(
                    "Refusing to materialize "
                            + childCount
                            + " aligned /"
                            + childPrefixLength
                            + " children of "
                            + this
                            + " (limit "
                            + MAX_LIST_CHILDREN
                            + "); use alignedChildren() / first-fit / buddy instead");
        }
        List<Ipv6Cidr> result = new ArrayList<>(childCount.intValueExact());
        for (Ipv6Cidr child : alignedChildrenIterable(childPrefixLength)) {
            result.add(child);
        }
        return result;
    }

    public static Optional<Ipv6Address> ceilAligned(Ipv6Address address, int prefixLength) {
        Objects.requireNonNull(address, "address");
        validatePrefixLength(prefixLength);
        BigInteger blockSize = BigInteger.ONE.shiftLeft(128 - prefixLength);
        BigInteger aligned = ceilAligned(address.toBigInteger(), blockSize);
        if (aligned.compareTo(Ipv6Address.MAX_VALUE) > 0) {
            return Optional.empty();
        }
        // aligned == 2^128 is overflow past address space
        if (aligned.bitLength() > 128) {
            return Optional.empty();
        }
        return Optional.of(Ipv6Address.ofBigInteger(aligned));
    }

    public static Ipv6Address floorAligned(Ipv6Address address, int prefixLength) {
        Objects.requireNonNull(address, "address");
        validatePrefixLength(prefixLength);
        BigInteger bits = address.toBigInteger().and(prefixMask(prefixLength));
        return Ipv6Address.ofBigInteger(bits);
    }

    /**
     * First aligned block of {@code prefixLength} that fits entirely inside the half-open
     * address range {@code [rangeStart, rangeEndExclusive)}.
     */
    public static Optional<Ipv6Cidr> firstAlignedBlockInRange(
            Ipv6Address rangeStart,
            Ipv6Address rangeEndExclusive,
            int prefixLength) {
        Objects.requireNonNull(rangeStart, "rangeStart");
        Objects.requireNonNull(rangeEndExclusive, "rangeEndExclusive");
        validatePrefixLength(prefixLength);
        if (rangeEndExclusive.isLessThanOrEqual(rangeStart)) {
            return Optional.empty();
        }
        return firstAlignedInUnsignedRange(
                rangeStart.toBigInteger(),
                rangeEndExclusive.toBigInteger(),
                prefixLength);
    }

    public static Optional<Ipv6Cidr> firstAlignedInUnsignedRange(
            BigInteger rangeStart,
            BigInteger rangeEndExclusive,
            int prefixLength) {
        if (rangeEndExclusive.compareTo(rangeStart) <= 0) {
            return Optional.empty();
        }
        BigInteger blockSize = BigInteger.ONE.shiftLeft(128 - prefixLength);
        BigInteger start = ceilAligned(rangeStart, blockSize);
        if (start.compareTo(rangeEndExclusive) >= 0
                || start.add(blockSize).compareTo(rangeEndExclusive) > 0) {
            return Optional.empty();
        }
        if (start.compareTo(Ipv6Address.MAX_VALUE) > 0 || start.bitLength() > 128) {
            return Optional.empty();
        }
        return Optional.of(of(Ipv6Address.ofBigInteger(start), prefixLength));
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
        if (prefixLength < 0 || prefixLength > 128) {
            throw new InvalidCidrException(
                    "Prefix length must be in [0, 128], got: " + prefixLength);
        }
    }

    /**
     * Netmask bits for a prefix. {@code /0} → {@code 0}; {@code /128} → all ones.
     */
    static BigInteger prefixMask(int prefixLength) {
        if (prefixLength == 0) {
            return BigInteger.ZERO;
        }
        if (prefixLength == 128) {
            return Ipv6Address.MAX_VALUE;
        }
        return Ipv6Address.MAX_VALUE.shiftLeft(128 - prefixLength).and(Ipv6Address.MAX_VALUE);
    }

    /** Rounds {@code value} up to the next multiple of {@code blockSize} (power of two). */
    static BigInteger ceilAligned(BigInteger value, BigInteger blockSize) {
        if (blockSize.signum() <= 0 || blockSize.bitCount() != 1) {
            throw new IllegalArgumentException("blockSize must be a power of two: " + blockSize);
        }
        if (value.signum() < 0) {
            throw new IllegalArgumentException("value must be non-negative: " + value);
        }
        BigInteger mask = blockSize.subtract(BigInteger.ONE);
        if (value.and(mask).equals(BigInteger.ZERO)) {
            return value;
        }
        // andNot(mask) == & ~mask without BigInteger.not() sign-extension pitfalls
        return value.add(mask).andNot(mask);
    }

    @Override
    public int compareTo(Ipv6Cidr other) {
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
        if (!(obj instanceof Ipv6Cidr other)) {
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
    public record BuddyPair(Ipv6Cidr lower, Ipv6Cidr upper) {
        public BuddyPair {
            Objects.requireNonNull(lower, "lower");
            Objects.requireNonNull(upper, "upper");
        }
    }

    private static final class AlignedBlockIterator implements Iterator<Ipv6Cidr> {
        private BigInteger nextStart;
        private final BigInteger blockSize;
        private final int prefixLength;
        private final BigInteger endExclusive;

        AlignedBlockIterator(
                BigInteger start,
                BigInteger blockSize,
                int prefixLength,
                BigInteger endExclusive) {
            this.nextStart = start;
            this.blockSize = blockSize;
            this.prefixLength = prefixLength;
            this.endExclusive = endExclusive;
        }

        @Override
        public boolean hasNext() {
            return nextStart.compareTo(endExclusive) < 0
                    && nextStart.add(blockSize).compareTo(endExclusive) <= 0;
        }

        @Override
        public Ipv6Cidr next() {
            if (!hasNext()) {
                throw new NoSuchElementException();
            }
            Ipv6Cidr block = of(Ipv6Address.ofBigInteger(nextStart), prefixLength);
            nextStart = nextStart.add(blockSize);
            return block;
        }
    }
}
