package com.sahared.ipam.pool;

import com.sahared.ipam.allocation.AllocationService;
import com.sahared.ipam.allocation.AllocationResponse;
import com.sahared.ipam.allocation.CreateAllocationRequest;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/pools")
public class PoolController {

    private final PoolService poolService;
    private final AllocationService allocationService;

    public PoolController(PoolService poolService, AllocationService allocationService) {
        this.poolService = poolService;
        this.allocationService = allocationService;
    }

    @PostMapping
    public ResponseEntity<PoolResponse> create(@Valid @RequestBody CreatePoolRequest request) {
        Pool created = poolService.create(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(PoolResponse.from(created));
    }

    @GetMapping("/{id}")
    public PoolResponse get(@PathVariable UUID id) {
        return PoolResponse.from(poolService.get(id));
    }

    @PostMapping("/{id}/allocations")
    public ResponseEntity<AllocationResponse> allocate(
            @PathVariable UUID id,
            @Valid @RequestBody CreateAllocationRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(AllocationResponse.from(allocationService.allocateByCidr(id, request)));
    }
}
