package com.sahared.ipam.allocation;

import java.time.Instant;
import java.util.UUID;

public record Allocation(
        UUID id,
        UUID poolId,
        String cidr,
        String owner,
        String reason,
        String ticket,
        String idempotencyKey,
        String status,
        Instant releasedAt,
        Instant reusableAfter,
        Instant createdAt,
        Instant updatedAt) {
}
