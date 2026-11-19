package com.sahared.ipam.allocation;

import com.sahared.ipam.web.ApiException;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/allocations")
public class AllocationController {

    private final AllocationService allocationService;

    public AllocationController(AllocationService allocationService) {
        this.allocationService = allocationService;
    }

    @GetMapping
    public AllocationResponse whoOwns(@RequestParam("ip") String ip) {
        return allocationService.findByIp(ip)
                .map(AllocationResponse::from)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND,
                        "No allocation",
                        "No active allocation covers IP " + ip));
    }

    @DeleteMapping("/{id}")
    public AllocationResponse release(@PathVariable UUID id) {
        return AllocationResponse.from(allocationService.release(id));
    }
}
