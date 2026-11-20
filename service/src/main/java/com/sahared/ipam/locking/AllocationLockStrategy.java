package com.sahared.ipam.locking;

import java.util.UUID;
import java.util.function.Supplier;

/**
 * Serializes (or deliberately does not serialize) concurrent allocate work for
 * one pool. Always used inside an open Spring transaction so locks are
 * transaction-scoped.
 *
 * <p>GiST {@code EXCLUDE} on {@code allocation} is independent of this strategy
 * and remains the final non-overlap guard.
 */
public interface AllocationLockStrategy {

    LockStrategyType type();

    /**
     * Acquire any strategy-specific lock for {@code poolId}, then run {@code work}.
     */
    <T> T withPoolLock(UUID poolId, Supplier<T> work);

    /**
     * Whether allocate-by-size should recompute and retry after a GiST exclusion
     * conflict ({@code 23P01}). Optimistic only.
     */
    default boolean retriesOnExclusionConflict() {
        return false;
    }

    /** Cap on optimistic exclusion retries (ignored when not retrying). */
    default int maxExclusionRetries() {
        return 0;
    }
}
