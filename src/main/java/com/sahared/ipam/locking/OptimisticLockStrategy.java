package com.sahared.ipam.locking;

import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

/**
 * No pre-lock. Concurrent first-fit inserts race on GiST {@code EXCLUDE}; losers
 * recompute the next candidate and retry with a short jittered backoff.
 *
 * <p>Best for many cold pools / low contention. Hot single-pool workloads tend
 * to produce retry storms — measure before preferring this over advisory.
 */
public final class OptimisticLockStrategy implements AllocationLockStrategy {

    private final int maxExclusionRetries;

    public OptimisticLockStrategy(int maxExclusionRetries) {
        if (maxExclusionRetries < 1) {
            throw new IllegalArgumentException("maxExclusionRetries must be >= 1");
        }
        this.maxExclusionRetries = maxExclusionRetries;
    }

    @Override
    public LockStrategyType type() {
        return LockStrategyType.OPTIMISTIC;
    }

    @Override
    public <T> T withPoolLock(UUID poolId, Supplier<T> work) {
        return work.get();
    }

    @Override
    public boolean retriesOnExclusionConflict() {
        return true;
    }

    @Override
    public int maxExclusionRetries() {
        return maxExclusionRetries;
    }

    /**
     * Tiny capped jitter so concurrent losers do not retry in lockstep. Kept short
     * because optimistic allocate already skips the failed candidate.
     */
    public static void backoffBeforeRetry(int attempt) {
        int capMs = Math.min(8, attempt);
        if (capMs <= 0) {
            return;
        }
        int sleepMs = ThreadLocalRandom.current().nextInt(0, capMs + 1);
        if (sleepMs <= 0) {
            return;
        }
        try {
            Thread.sleep(sleepMs);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }
}
