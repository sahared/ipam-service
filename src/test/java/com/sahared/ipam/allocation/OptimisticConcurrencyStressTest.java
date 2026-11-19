package com.sahared.ipam.allocation;

import com.sahared.ipam.locking.LockStrategyType;
import org.springframework.test.context.TestPropertySource;

/**
 * Optimistic correctness under concurrent allocate-by-size.
 *
 * <p>Uses a narrower latch than advisory/pessimistic (50×200). A single hot pool
 * with first-fit + GiST {@code EXCLUDE} deadlocks heavily at high fan-in — that
 * cliff is why production defaults to advisory. This test still uses a real
 * start-gun race and asserts unique CIDRs + zero overlapping live pairs.
 */
@TestPropertySource(properties = {
        "ipam.locking.strategy=optimistic",
        "ipam.locking.optimistic-max-retries=128"
})
class OptimisticConcurrencyStressTest extends AbstractAllocationConcurrencyStressTest {

    @Override
    protected LockStrategyType expectedStrategy() {
        return LockStrategyType.OPTIMISTIC;
    }

    @Override
    protected int threads() {
        return 4;
    }

    @Override
    protected int perThread() {
        return 50;
    }
}
