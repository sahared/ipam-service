package com.sahared.ipam.pool;

import com.sahared.ipam.audit.AuditEventType;
import com.sahared.ipam.audit.AuditService;
import com.sahared.ipam.cidr.Cidrs;
import com.sahared.ipam.cidr.IpFamily;
import com.sahared.ipam.web.ApiException;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PoolService {

    private final PoolRepository poolRepository;
    private final AuditService auditService;

    public PoolService(PoolRepository poolRepository, AuditService auditService) {
        this.poolRepository = poolRepository;
        this.auditService = auditService;
    }

    @Transactional
    public Pool create(CreatePoolRequest request) {
        Cidrs.ParsedCidr cidr = Cidrs.parse(request.cidr());
        String normalized = cidr.normalized();
        int cooldown = request.cooldownSeconds() == null ? 0 : request.cooldownSeconds();

        UUID parentId = request.parentId();
        if (parentId != null) {
            Pool parent = poolRepository.findById(parentId)
                    .orElseThrow(() -> new ApiException(
                            HttpStatus.NOT_FOUND,
                            "Parent not found",
                            "No pool with id " + parentId));
            Cidrs.ParsedCidr parentCidr = Cidrs.parse(parent.cidr());
            rejectMixedFamily(parentCidr.family(), cidr.family(), parent.cidr(), normalized);
            if (!parentCidr.contains(cidr)) {
                throw new ApiException(
                        HttpStatus.UNPROCESSABLE_ENTITY,
                        "Child outside parent",
                        "Child CIDR " + normalized + " is not contained in parent "
                                + parent.cidr());
            }
            if (poolRepository.overlapsSiblings(parentId, normalized)) {
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        "Sibling overlap",
                        "Child CIDR " + normalized + " overlaps an existing sibling pool");
            }
        } else if (poolRepository.overlapsSiblings(null, normalized)) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "Root overlap",
                    "Root CIDR " + normalized + " overlaps an existing root pool");
        }

        try {
            Pool created = poolRepository.insert(
                    parentId, normalized, request.name().trim(), cooldown);
            auditService.record(
                    AuditEventType.POOL_CREATED,
                    created.id(),
                    null,
                    "api",
                    "pool create",
                    null,
                    "name=" + created.name() + " cidr=" + created.cidr());
            return created;
        } catch (DataIntegrityViolationException ex) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "Sibling overlap",
                    "Pool CIDR overlaps an existing sibling (exclusion constraint)",
                    ex);
        }
    }

    public Pool get(UUID id) {
        return poolRepository.findById(id)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND,
                        "Pool not found",
                        "No pool with id " + id));
    }

    public static void rejectMixedFamily(
            IpFamily poolFamily, IpFamily requestedFamily, String poolCidr, String requested) {
        if (poolFamily != requestedFamily) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "Address family mismatch",
                    "Requested "
                            + requestedFamily
                            + " CIDR "
                            + requested
                            + " cannot be used with "
                            + poolFamily
                            + " pool "
                            + poolCidr
                            + " (mixed families in one pool are not supported)");
        }
    }
}
