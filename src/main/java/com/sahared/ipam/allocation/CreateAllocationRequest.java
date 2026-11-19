package com.sahared.ipam.allocation;

import jakarta.validation.constraints.NotBlank;

/**
 * Allocate by exact {@code cidr} <em>or</em> by {@code prefixLength} (first-fit).
 * Exactly one of those two fields must be set; validated in the service.
 */
public record CreateAllocationRequest(
        String cidr,
        Integer prefixLength,
        @NotBlank String owner,
        String reason,
        String ticket) {
}
