package com.sahared.ipam.audit;

import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuditService {

    private final AuditRepository auditRepository;

    public AuditService(AuditRepository auditRepository) {
        this.auditRepository = auditRepository;
    }

    @Transactional
    public AuditEvent record(
            AuditEventType eventType,
            UUID poolId,
            UUID allocationId,
            String actor,
            String reason,
            String ticket,
            String detail) {
        return auditRepository.insert(
                eventType, poolId, allocationId, actor, reason, ticket, detail);
    }

    public List<AuditEvent> forPool(UUID poolId, int limit) {
        return auditRepository.findByPoolId(poolId, limit);
    }

    public List<AuditEvent> forAllocation(UUID allocationId, int limit) {
        return auditRepository.findByAllocationId(allocationId, limit);
    }
}
