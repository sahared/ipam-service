package com.sahared.ipam.utilization;

import com.sahared.ipam.cidr.FirstFitGapWalker;
import com.sahared.ipam.cidr.Ipv4Cidr;
import com.sahared.ipam.cidr.Ipv6Cidr;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Pure utilization / fragmentation math over a pool CIDR and occupying blocks.
 * No I/O — unit-testable without Postgres. IPv6 uses {@link BigInteger} /
 * prefix-based gap math (never enumerates {@code 2^64} addresses).
 */
public final class UtilizationCalculator {

    private static final MathContext PCT = new MathContext(16, RoundingMode.HALF_UP);

    private UtilizationCalculator() {
    }

    public static PoolUtilization compute(Ipv4Cidr pool, List<Ipv4Cidr> occupied) {
        Objects.requireNonNull(pool, "pool");
        Objects.requireNonNull(occupied, "occupied");

        BigInteger poolSize = BigInteger.valueOf(pool.addressCount());
        BigInteger allocated = occupied.stream()
                .filter(Objects::nonNull)
                .filter(pool::contains)
                .map(c -> BigInteger.valueOf(c.addressCount()))
                .reduce(BigInteger.ZERO, BigInteger::add);
        if (allocated.compareTo(poolSize) > 0) {
            allocated = poolSize;
        }
        BigInteger free = poolSize.subtract(allocated);
        double utilPercent = percent(allocated, poolSize);

        List<FirstFitGapWalker.FreeRange> freeRanges =
                FirstFitGapWalker.freeRanges(pool, occupied);

        BigInteger largestFree = BigInteger.ZERO;
        for (FirstFitGapWalker.FreeRange range : freeRanges) {
            BigInteger count = BigInteger.valueOf(range.addressCount());
            if (count.compareTo(largestFree) > 0) {
                largestFree = count;
            }
        }

        Optional<LargestAligned> largestAligned = findLargestAlignedFreeV4(pool, freeRanges);

        return new PoolUtilization(
                poolSize,
                allocated,
                free,
                round4(utilPercent),
                largestFree,
                largestAligned.map(LargestAligned::prefixLength).orElse(null),
                largestAligned.map(LargestAligned::cidr).orElse(null),
                round4(fragmentation(free, largestFree)));
    }

    public static PoolUtilization compute(Ipv6Cidr pool, List<Ipv6Cidr> occupied) {
        Objects.requireNonNull(pool, "pool");
        Objects.requireNonNull(occupied, "occupied");

        BigInteger poolSize = pool.addressCount();
        BigInteger allocated = occupied.stream()
                .filter(Objects::nonNull)
                .filter(pool::contains)
                .map(Ipv6Cidr::addressCount)
                .reduce(BigInteger.ZERO, BigInteger::add);
        if (allocated.compareTo(poolSize) > 0) {
            allocated = poolSize;
        }
        BigInteger free = poolSize.subtract(allocated);
        double utilPercent = percent(allocated, poolSize);

        List<FirstFitGapWalker.Ipv6FreeRange> freeRanges =
                FirstFitGapWalker.freeRanges(pool, occupied);

        BigInteger largestFree = BigInteger.ZERO;
        for (FirstFitGapWalker.Ipv6FreeRange range : freeRanges) {
            if (range.addressCount().compareTo(largestFree) > 0) {
                largestFree = range.addressCount();
            }
        }

        Optional<LargestAligned> largestAligned = findLargestAlignedFreeV6(pool, freeRanges);

        return new PoolUtilization(
                poolSize,
                allocated,
                free,
                round4(utilPercent),
                largestFree,
                largestAligned.map(LargestAligned::prefixLength).orElse(null),
                largestAligned.map(LargestAligned::cidr).orElse(null),
                round4(fragmentation(free, largestFree)));
    }

    private static double percent(BigInteger part, BigInteger whole) {
        if (whole.signum() == 0) {
            return 0.0;
        }
        return new BigDecimal(part)
                .multiply(BigDecimal.valueOf(100))
                .divide(new BigDecimal(whole), PCT)
                .doubleValue();
    }

    private static double fragmentation(BigInteger free, BigInteger largestFree) {
        if (free.signum() == 0 || largestFree.signum() == 0) {
            return 1.0;
        }
        double ratio = new BigDecimal(largestFree)
                .divide(new BigDecimal(free), PCT)
                .doubleValue();
        double fragmentation = 1.0 - ratio;
        return fragmentation < 0.0 ? 0.0 : fragmentation;
    }

    static Optional<LargestAligned> findLargestAlignedFreeV4(
            Ipv4Cidr pool, List<FirstFitGapWalker.FreeRange> freeRanges) {
        int bestPrefix = Integer.MAX_VALUE;
        Ipv4Cidr best = null;

        for (FirstFitGapWalker.FreeRange range : freeRanges) {
            long count = range.addressCount();
            if (count <= 0L) {
                continue;
            }
            int maxBlockBits = 63 - Long.numberOfLeadingZeros(count);
            int minPrefix = Math.max(pool.prefixLength(), 32 - maxBlockBits);
            for (int prefix = minPrefix; prefix <= 32; prefix++) {
                Optional<Ipv4Cidr> fit = FirstFitGapWalker.firstAlignedInUnsignedRange(
                        range.start().toUnsignedLong(),
                        range.start().toUnsignedLong() + range.addressCount(),
                        prefix);
                if (fit.isPresent() && prefix < bestPrefix) {
                    bestPrefix = prefix;
                    best = fit.get();
                    break;
                }
            }
        }

        if (best == null) {
            return Optional.empty();
        }
        return Optional.of(new LargestAligned(bestPrefix, best.toString()));
    }

    /**
     * Largest power-of-two aligned IPv6 CIDR that fits in any free half-open range.
     * Uses {@code bitLength} of the free address count — never walks individual addresses.
     */
    static Optional<LargestAligned> findLargestAlignedFreeV6(
            Ipv6Cidr pool, List<FirstFitGapWalker.Ipv6FreeRange> freeRanges) {
        int bestPrefix = Integer.MAX_VALUE;
        Ipv6Cidr best = null;

        for (FirstFitGapWalker.Ipv6FreeRange range : freeRanges) {
            BigInteger count = range.addressCount();
            if (count.signum() <= 0) {
                continue;
            }
            // floor(log2(count)) = bitLength - 1 for positive BigInteger
            int maxBlockBits = count.bitLength() - 1;
            int minPrefix = Math.max(pool.prefixLength(), 128 - maxBlockBits);
            BigInteger rangeStart = range.start().toBigInteger();
            BigInteger rangeEnd = rangeStart.add(count);
            for (int prefix = minPrefix; prefix <= 128; prefix++) {
                Optional<Ipv6Cidr> fit =
                        Ipv6Cidr.firstAlignedInUnsignedRange(rangeStart, rangeEnd, prefix);
                if (fit.isPresent() && prefix < bestPrefix) {
                    bestPrefix = prefix;
                    best = fit.get();
                    break;
                }
            }
        }

        if (best == null) {
            return Optional.empty();
        }
        return Optional.of(new LargestAligned(bestPrefix, best.toString()));
    }

    private static double round4(double value) {
        return Math.round(value * 10000.0) / 10000.0;
    }

    record LargestAligned(int prefixLength, String cidr) {
    }
}
