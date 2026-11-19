package com.sahared.ipam.pool;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.util.UUID;

public record CreatePoolRequest(
        @NotBlank String name,
        @NotBlank String cidr,
        UUID parentId,
        @Min(0) Integer cooldownSeconds) {
}
