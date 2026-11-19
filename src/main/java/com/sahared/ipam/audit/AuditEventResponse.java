package com.sahared.ipam.audit;

import java.time.Instant;
import java.util.UUID;

public record AuditEventResponse(
        UUID id,
        String eventType,
        UUID poolId,
        UUID allocationId,
        String actor,
        String reason,
        String ticket,
        String detail,
        Instant createdAt) {

    public static AuditEventResponse from(AuditEvent event) {
        return new AuditEventResponse(
                event.id(),
                event.eventType().name(),
                event.poolId(),
                event.allocationId(),
                event.actor(),
                event.reason(),
                event.ticket(),
                event.detail(),
                event.createdAt());
    }
}
