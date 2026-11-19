package com.sahared.ipam.pool;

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
        Instant updatedAt) {

    public static PoolResponse from(Pool pool) {
        return new PoolResponse(
                pool.id(),
                pool.parentId(),
                pool.cidr(),
                pool.name(),
                pool.version(),
                pool.cooldownSeconds(),
                pool.createdAt(),
                pool.updatedAt());
    }
}
