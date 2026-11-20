package com.sahared.ipam.audit;

import java.time.Instant;
import java.util.UUID;

public record AuditEvent(
        UUID id,
        AuditEventType eventType,
        UUID poolId,
        UUID allocationId,
        String actor,
        String reason,
        String ticket,
        String detail,
        Instant createdAt) {
}
