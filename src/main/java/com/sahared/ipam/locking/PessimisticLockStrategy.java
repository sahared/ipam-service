package com.sahared.ipam.locking;

import com.sahared.ipam.pool.PoolRepository;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Locks the parent pool row with {@code SELECT … FOR UPDATE} for the rest of
 * the transaction. Simple demo path; contends with any other pool-row writers.
 */
public final class PessimisticLockStrategy implements AllocationLockStrategy {

    private final PoolRepository poolRepository;

    public PessimisticLockStrategy(PoolRepository poolRepository) {
        this.poolRepository = poolRepository;
    }

    @Override
    public LockStrategyType type() {
        return LockStrategyType.PESSIMISTIC;
    }

    @Override
    public <T> T withPoolLock(UUID poolId, Supplier<T> work) {
        poolRepository.lockForUpdate(poolId);
        return work.get();
    }
}
