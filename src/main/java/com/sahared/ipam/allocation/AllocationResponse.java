package com.sahared.ipam.allocation;

import java.time.Instant;
import java.util.UUID;

public record AllocationResponse(
        UUID id,
        UUID poolId,
        String cidr,
        String owner,
        String reason,
        String ticket,
        String status,
        Instant releasedAt,
        Instant reusableAfter,
        Instant createdAt) {

    public static AllocationResponse from(Allocation allocation) {
        return new AllocationResponse(
                allocation.id(),
                allocation.poolId(),
                allocation.cidr(),
                allocation.owner(),
                allocation.reason(),
                allocation.ticket(),
                allocation.status(),
                allocation.releasedAt(),
                allocation.reusableAfter(),
                allocation.createdAt());
    }
}
