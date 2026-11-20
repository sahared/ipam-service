package com.sahared.ipam.allocation;

/**
 * Outcome of an allocate call. {@code replayed} is true when an existing row
 * was returned for a repeated {@code Idempotency-Key}.
 */
public record AllocateResult(Allocation allocation, boolean replayed) {
}
