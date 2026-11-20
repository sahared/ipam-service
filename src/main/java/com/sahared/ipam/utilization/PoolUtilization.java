package com.sahared.ipam.utilization;

import java.math.BigInteger;

/**
 * Snapshot of pool address-space usage and fragmentation.
 *
 * <p>Address counts use {@link BigInteger} so IPv6 pools ({@code /64} =
 * {@code 2^64} addresses) do not overflow {@code long}.
 *
 * <p>{@code utilizationPercent} = allocated addresses / pool size × 100.
 * {@code fragmentationIndex} ≈ {@code 1 - (largestFree / totalFree)} when free
 * space exists; {@code 0} when empty or fully free in one contiguous block;
 * {@code 1} when fully allocated (no free space).
 */
public record PoolUtilization(
        BigInteger poolAddressCount,
        BigInteger allocatedAddressCount,
        BigInteger freeAddressCount,
        double utilizationPercent,
        BigInteger largestFreeBlockAddresses,
        Integer largestFreeBlockPrefixLength,
        String largestFreeBlockCidr,
        double fragmentationIndex) {

    public boolean aboveThreshold(double percent) {
        return utilizationPercent >= percent;
    }
}
