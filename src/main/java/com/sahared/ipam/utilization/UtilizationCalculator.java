package com.sahared.ipam.utilization;

import com.sahared.ipam.cidr.FirstFitGapWalker;
import com.sahared.ipam.cidr.Ipv4Cidr;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Pure utilization / fragmentation math over a pool CIDR and occupying blocks.
 * No I/O — unit-testable without Postgres.
 */
public final class UtilizationCalculator {

    private UtilizationCalculator() {
    }

    public static PoolUtilization compute(Ipv4Cidr pool, List<Ipv4Cidr> occupied) {
        Objects.requireNonNull(pool, "pool");
        Objects.requireNonNull(occupied, "occupied");

        long poolSize = pool.addressCount();
        long allocated = occupied.stream()
                .filter(Objects::nonNull)
                .filter(pool::contains)
                .mapToLong(Ipv4Cidr::addressCount)
                .sum();
        if (allocated > poolSize) {
            // Overlap should be impossible under GiST; clamp for defensive math.
            allocated = poolSize;
        }
        long free = poolSize - allocated;
        double utilPercent = poolSize == 0L
                ? 0.0
                : (100.0 * allocated) / (double) poolSize;

        List<FirstFitGapWalker.FreeRange> freeRanges =
                FirstFitGapWalker.freeRanges(pool, occupied);

        long largestFree = 0L;
        for (FirstFitGapWalker.FreeRange range : freeRanges) {
            if (range.addressCount() > largestFree) {
                largestFree = range.addressCount();
            }
        }

        Optional<LargestAligned> largestAligned = findLargestAlignedFree(pool, freeRanges);

        double fragmentation;
        if (free == 0L) {
            fragmentation = 1.0;
        } else if (largestFree == 0L) {
            fragmentation = 1.0;
        } else {
            fragmentation = 1.0 - ((double) largestFree / (double) free);
            if (fragmentation < 0.0) {
                fragmentation = 0.0;
            }
        }

        return new PoolUtilization(
                poolSize,
                allocated,
                free,
                round4(utilPercent),
                largestFree,
                largestAligned.map(LargestAligned::prefixLength).orElse(null),
                largestAligned.map(LargestAligned::cidr).orElse(null),
                round4(fragmentation));
    }

    /**
     * Largest power-of-two aligned CIDR that fits in any free half-open range
     * (answers “what’s the biggest /n I can still allocate?”).
     */
    static Optional<LargestAligned> findLargestAlignedFree(
            Ipv4Cidr pool, List<FirstFitGapWalker.FreeRange> freeRanges) {
        int bestPrefix = Integer.MAX_VALUE;
        Ipv4Cidr best = null;

        for (FirstFitGapWalker.FreeRange range : freeRanges) {
            long count = range.addressCount();
            if (count <= 0L) {
                continue;
            }
            // Max prefix length that can fit = floor(log2(count)) addresses → prefix = 32 - that.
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
                    break; // smaller prefix = larger block; first hit is best for this gap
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
