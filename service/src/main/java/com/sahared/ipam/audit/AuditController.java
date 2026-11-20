package com.sahared.ipam.audit;

import com.sahared.ipam.allocation.AllocationService;
import com.sahared.ipam.pool.PoolService;
import com.sahared.ipam.web.ApiException;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1")
public class AuditController {

    private final AuditService auditService;
    private final PoolService poolService;
    private final AllocationService allocationService;

    public AuditController(
            AuditService auditService,
            PoolService poolService,
            AllocationService allocationService) {
        this.auditService = auditService;
        this.poolService = poolService;
        this.allocationService = allocationService;
    }

    @GetMapping("/pools/{poolId}/audit")
    public List<AuditEventResponse> byPool(
            @PathVariable UUID poolId,
            @RequestParam(name = "limit", defaultValue = "50") int limit) {
        poolService.get(poolId); // 404 if missing
        return auditService.forPool(poolId, limit).stream()
                .map(AuditEventResponse::from)
                .toList();
    }

    @GetMapping("/allocations/{allocationId}/audit")
    public List<AuditEventResponse> byAllocation(
            @PathVariable UUID allocationId,
            @RequestParam(name = "limit", defaultValue = "50") int limit) {
        allocationService.findById(allocationId)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND,
                        "Allocation not found",
                        "No allocation with id " + allocationId));
        return auditService.forAllocation(allocationId, limit).stream()
                .map(AuditEventResponse::from)
                .toList();
    }
}
