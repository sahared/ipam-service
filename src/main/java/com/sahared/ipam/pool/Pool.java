package com.sahared.ipam.pool;

import java.time.Instant;
import java.util.UUID;

public record Pool(
        UUID id,
        UUID parentId,
        String cidr,
        String name,
        long version,
        int cooldownSeconds,
        Instant createdAt,
        Instant updatedAt) {
}
