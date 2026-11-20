package com.sahared.ipam.pool;

import com.sahared.ipam.utilization.PoolUtilization;
import java.math.BigInteger;
import java.time.Instant;
import java.util.UUID;

public record PoolResponse(
        UUID id,
        UUID parentId,
        String cidr,
        String name,
        long version,
        int cooldownSeconds,
        Instant createdAt,
        Instant updatedAt,
        UtilizationView utilization) {

    public static PoolResponse from(Pool pool) {
        return from(pool, null);
    }

    public static PoolResponse from(Pool pool, PoolUtilization utilization) {
        return new PoolResponse(
                pool.id(),
                pool.parentId(),
                pool.cidr(),
                pool.name(),
                pool.version(),
                pool.cooldownSeconds(),
                pool.createdAt(),
                pool.updatedAt(),
                utilization == null ? null : UtilizationView.from(utilization));
    }

    public record UtilizationView(
            BigInteger poolAddressCount,
            BigInteger allocatedAddressCount,
            BigInteger freeAddressCount,
            double utilizationPercent,
            BigInteger largestFreeBlockAddresses,
            Integer largestFreeBlockPrefixLength,
            String largestFreeBlockCidr,
            double fragmentationIndex) {

        public static UtilizationView from(PoolUtilization u) {
            return new UtilizationView(
                    u.poolAddressCount(),
                    u.allocatedAddressCount(),
                    u.freeAddressCount(),
                    u.utilizationPercent(),
                    u.largestFreeBlockAddresses(),
                    u.largestFreeBlockPrefixLength(),
                    u.largestFreeBlockCidr(),
                    u.fragmentationIndex());
        }
    }
}
