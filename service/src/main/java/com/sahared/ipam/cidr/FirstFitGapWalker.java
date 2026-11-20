package com.sahared.ipam.cidr;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * First-fit gap walker over a parent pool CIDR (IPv4 or IPv6).
 *
 * <p>Sorts occupied blocks, walks free half-open gaps, and returns the first
 * aligned candidate of the requested prefix length (or every free gap).
 * IPv6 paths use {@link BigInteger} and never materialize per-address sets.
 */
public final class FirstFitGapWalker {

    private FirstFitGapWalker() {
    }

    /**
     * First aligned block of {@code prefixLength} that fits in a free gap of
     * {@code pool} after subtracting {@code occupied} (already allocated / cooling).
     *
     * @throws InvalidCidrException if {@code prefixLength} is shorter than the pool
     */
    public static Optional<Ipv4Cidr> findFirstFit(
            Ipv4Cidr pool,
            List<Ipv4Cidr> occupied,
            int prefixLength) {
        Objects.requireNonNull(pool, "pool");
        Objects.requireNonNull(occupied, "occupied");
        validateChildPrefix(pool, prefixLength);

        long cursor = pool.networkAddress().toUnsignedLong();
        long poolEndExclusive = cursor + pool.addressCount();

        for (Ipv4Cidr block : sortedContained(pool, occupied)) {
            long blockStart = block.networkAddress().toUnsignedLong();
            long blockEndExclusive = blockStart + block.addressCount();
            if (blockStart > cursor) {
                Optional<Ipv4Cidr> fit =
                        firstAlignedInUnsignedRange(cursor, blockStart, prefixLength);
                if (fit.isPresent()) {
                    return fit;
                }
            }
            if (blockEndExclusive > cursor) {
                cursor = blockEndExclusive;
            }
        }
        return firstAlignedInUnsignedRange(cursor, poolEndExclusive, prefixLength);
    }

    /**
     * Maximal free half-open address ranges inside {@code pool} after removing
     * {@code occupied} blocks.
     */
    public static List<FreeRange> freeRanges(Ipv4Cidr pool, List<Ipv4Cidr> occupied) {
        Objects.requireNonNull(pool, "pool");
        Objects.requireNonNull(occupied, "occupied");

        List<FreeRange> ranges = new ArrayList<>();
        long cursor = pool.networkAddress().toUnsignedLong();
        long poolEndExclusive = cursor + pool.addressCount();

        for (Ipv4Cidr block : sortedContained(pool, occupied)) {
            long blockStart = block.networkAddress().toUnsignedLong();
            long blockEndExclusive = blockStart + block.addressCount();
            if (blockStart > cursor) {
                ranges.add(FreeRange.ofUnsigned(cursor, blockStart));
            }
            if (blockEndExclusive > cursor) {
                cursor = blockEndExclusive;
            }
        }
        if (poolEndExclusive > cursor) {
            ranges.add(FreeRange.ofUnsigned(cursor, poolEndExclusive));
        }
        return List.copyOf(ranges);
    }

    private static List<Ipv4Cidr> sortedContained(Ipv4Cidr pool, List<Ipv4Cidr> occupied) {
        return occupied.stream()
                .filter(Objects::nonNull)
                .filter(pool::contains)
                .sorted(Comparator.naturalOrder())
                .toList();
    }

    private static void validateChildPrefix(Ipv4Cidr pool, int prefixLength) {
        if (prefixLength < 0 || prefixLength > 32) {
            throw new InvalidCidrException(
                    "Prefix length must be in [0, 32], got: " + prefixLength);
        }
        if (prefixLength < pool.prefixLength()) {
            throw new InvalidCidrException(
                    "Requested /" + prefixLength
                            + " is larger than pool /" + pool.prefixLength());
        }
    }

    /** First aligned block of {@code prefixLength} in {@code [rangeStart, rangeEndExclusive)}. */
    public static Optional<Ipv4Cidr> firstAlignedInUnsignedRange(
            long rangeStart,
            long rangeEndExclusive,
            int prefixLength) {
        if (rangeEndExclusive <= rangeStart) {
            return Optional.empty();
        }
        long blockSize = 1L << (32 - prefixLength);
        long start = Ipv4Cidr.ceilAlignedUnsigned(rangeStart, blockSize);
        if (start >= rangeEndExclusive || start + blockSize > rangeEndExclusive) {
            return Optional.empty();
        }
        return Optional.of(Ipv4Cidr.of(Ipv4Address.ofUnsignedLong(start), prefixLength));
    }

    /**
     * Half-open free address range {@code [start, endExclusive)}.
     * When {@code endExclusive} is {@code 2^32} (only for a {@code /0} pool
     * spanning the whole space), {@link #endExclusive()} is empty.
     */
    public record FreeRange(Ipv4Address start, Optional<Ipv4Address> endExclusive, long addressCount) {

        public FreeRange {
            Objects.requireNonNull(start, "start");
            Objects.requireNonNull(endExclusive, "endExclusive");
            if (addressCount <= 0L) {
                throw new IllegalArgumentException("addressCount must be positive");
            }
        }

        static FreeRange ofUnsigned(long start, long endExclusive) {
            long count = endExclusive - start;
            Optional<Ipv4Address> end = endExclusive > 0xFFFF_FFFFL
                    ? Optional.empty()
                    : Optional.of(Ipv4Address.ofUnsignedLong(endExclusive));
            return new FreeRange(Ipv4Address.ofUnsignedLong(start), end, count);
        }
    }

    // --- IPv6 ---

    /**
     * First aligned IPv6 block of {@code prefixLength} in a free gap of {@code pool}.
     *
     * @throws InvalidCidrException if {@code prefixLength} is shorter than the pool
     */
    public static Optional<Ipv6Cidr> findFirstFit(
            Ipv6Cidr pool,
            List<Ipv6Cidr> occupied,
            int prefixLength) {
        Objects.requireNonNull(pool, "pool");
        Objects.requireNonNull(occupied, "occupied");
        validateChildPrefix(pool, prefixLength);

        BigInteger cursor = pool.networkAddress().toBigInteger();
        BigInteger poolEndExclusive = cursor.add(pool.addressCount());

        for (Ipv6Cidr block : sortedContained(pool, occupied)) {
            BigInteger blockStart = block.networkAddress().toBigInteger();
            BigInteger blockEndExclusive = blockStart.add(block.addressCount());
            if (blockStart.compareTo(cursor) > 0) {
                Optional<Ipv6Cidr> fit =
                        Ipv6Cidr.firstAlignedInUnsignedRange(cursor, blockStart, prefixLength);
                if (fit.isPresent()) {
                    return fit;
                }
            }
            if (blockEndExclusive.compareTo(cursor) > 0) {
                cursor = blockEndExclusive;
            }
        }
        return Ipv6Cidr.firstAlignedInUnsignedRange(cursor, poolEndExclusive, prefixLength);
    }

    /** Maximal free half-open IPv6 ranges inside {@code pool}. */
    public static List<Ipv6FreeRange> freeRanges(Ipv6Cidr pool, List<Ipv6Cidr> occupied) {
        Objects.requireNonNull(pool, "pool");
        Objects.requireNonNull(occupied, "occupied");

        List<Ipv6FreeRange> ranges = new ArrayList<>();
        BigInteger cursor = pool.networkAddress().toBigInteger();
        BigInteger poolEndExclusive = cursor.add(pool.addressCount());

        for (Ipv6Cidr block : sortedContained(pool, occupied)) {
            BigInteger blockStart = block.networkAddress().toBigInteger();
            BigInteger blockEndExclusive = blockStart.add(block.addressCount());
            if (blockStart.compareTo(cursor) > 0) {
                ranges.add(Ipv6FreeRange.of(cursor, blockStart));
            }
            if (blockEndExclusive.compareTo(cursor) > 0) {
                cursor = blockEndExclusive;
            }
        }
        if (poolEndExclusive.compareTo(cursor) > 0) {
            ranges.add(Ipv6FreeRange.of(cursor, poolEndExclusive));
        }
        return List.copyOf(ranges);
    }

    private static List<Ipv6Cidr> sortedContained(Ipv6Cidr pool, List<Ipv6Cidr> occupied) {
        return occupied.stream()
                .filter(Objects::nonNull)
                .filter(pool::contains)
                .sorted(Comparator.naturalOrder())
                .toList();
    }

    private static void validateChildPrefix(Ipv6Cidr pool, int prefixLength) {
        if (prefixLength < 0 || prefixLength > 128) {
            throw new InvalidCidrException(
                    "Prefix length must be in [0, 128], got: " + prefixLength);
        }
        if (prefixLength < pool.prefixLength()) {
            throw new InvalidCidrException(
                    "Requested /" + prefixLength
                            + " is larger than pool /" + pool.prefixLength());
        }
    }

    /**
     * Half-open free IPv6 range {@code [start, endExclusive)}.
     * When {@code endExclusive} is {@code 2^128} (only for a full {@code /0} pool),
     * {@link #endExclusive()} is empty.
     */
    public record Ipv6FreeRange(
            Ipv6Address start, Optional<Ipv6Address> endExclusive, BigInteger addressCount) {

        public Ipv6FreeRange {
            Objects.requireNonNull(start, "start");
            Objects.requireNonNull(endExclusive, "endExclusive");
            Objects.requireNonNull(addressCount, "addressCount");
            if (addressCount.signum() <= 0) {
                throw new IllegalArgumentException("addressCount must be positive");
            }
        }

        static Ipv6FreeRange of(BigInteger start, BigInteger endExclusive) {
            BigInteger count = endExclusive.subtract(start);
            Optional<Ipv6Address> end = endExclusive.compareTo(Ipv6Address.MAX_VALUE) > 0
                    ? Optional.empty()
                    : Optional.of(Ipv6Address.ofBigInteger(endExclusive));
            return new Ipv6FreeRange(Ipv6Address.ofBigInteger(start), end, count);
        }
    }
}
