package com.sahared.ipam.allocation;

import com.sahared.ipam.locking.LockStrategyType;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties = "ipam.locking.strategy=pessimistic")
class PessimisticConcurrencyStressTest extends AbstractAllocationConcurrencyStressTest {

    @Override
    protected LockStrategyType expectedStrategy() {
        return LockStrategyType.PESSIMISTIC;
    }
}
