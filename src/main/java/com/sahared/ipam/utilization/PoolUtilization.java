package com.sahared.ipam.utilization;

/**
 * Snapshot of pool address-space usage and fragmentation.
 *
 * <p>{@code utilizationPercent} = allocated addresses / pool size × 100.
 * {@code fragmentationIndex} ≈ {@code 1 - (largestFree / totalFree)} when free
 * space exists; {@code 0} when empty or fully free in one contiguous block;
 * {@code 1} when fully allocated (no free space).
 */
public record PoolUtilization(
        long poolAddressCount,
        long allocatedAddressCount,
        long freeAddressCount,
        double utilizationPercent,
        long largestFreeBlockAddresses,
        Integer largestFreeBlockPrefixLength,
        String largestFreeBlockCidr,
        double fragmentationIndex) {

    public boolean aboveThreshold(double percent) {
        return utilizationPercent >= percent;
    }
}
