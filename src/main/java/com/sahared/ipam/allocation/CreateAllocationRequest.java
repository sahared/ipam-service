package com.sahared.ipam.allocation;

import jakarta.validation.constraints.NotBlank;

public record CreateAllocationRequest(
        @NotBlank String cidr,
        @NotBlank String owner,
        String reason,
        String ticket) {
}
