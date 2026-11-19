package com.sahared.ipam.allocation;

import static org.assertj.core.api.Assertions.assertThat;

import com.sahared.ipam.locking.LockStrategyType;
import com.sahared.ipam.pool.CreatePoolRequest;
import com.sahared.ipam.pool.Pool;
import com.sahared.ipam.pool.PoolService;
import com.sahared.ipam.support.PostgresTestcontainers;
import com.sahared.ipam.web.ApiException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Concurrent allocate-by-size stress: start-gun barrier, unique idempotency keys,
 * then assert uniqueness + SQL overlap invariant = 0.
 *
 * <p>Sizing: pool {@code 10.0.0.0/16}, ask {@code /30} → 16 384 slots.
 * {@code THREADS × PER_THREAD} must fit so every request can succeed.
 */
@SpringBootTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
abstract class AbstractAllocationConcurrencyStressTest {

    static final int PREFIX_LENGTH = 30;
    static final String POOL_CIDR = "10.0.0.0/16";

    /** Override to shrink optimistic hot-pool storms while keeping 50-way concurrency. */
    protected int threads() {
        return 50;
    }

    protected int perThread() {
        return 200;
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        PostgresTestcontainers.registerDatasource(registry);
        // Enough for the latch storm, but leave headroom under Postgres' default
        // max_connections=100 when other contexts briefly overlap.
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "55");
        registry.add("spring.datasource.hikari.connection-timeout", () -> "60000");
        registry.add("ipam.locking.optimistic-max-retries", () -> "512");
    }

    @Autowired
    private AllocationService allocationService;

    @Autowired
    private AllocationRepository allocationRepository;

    @Autowired
    private PoolService poolService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void cleanDatabase() {
        jdbcTemplate.execute("TRUNCATE allocation, pool CASCADE");
    }

    protected abstract LockStrategyType expectedStrategy();

    @Test
    void concurrentAllocateBySizeYieldsUniqueNonOverlappingCidrs() throws Exception {
        assertThat(allocationService.lockStrategy().type()).isEqualTo(expectedStrategy());

        Pool pool = poolService.create(
                new CreatePoolRequest("stress-" + expectedStrategy().name().toLowerCase(), POOL_CIDR, null, 0));
        UUID poolId = pool.id();

        int threadCount = threads();
        int perThreadCount = perThread();
        int total = threadCount * perThreadCount;
        CountDownLatch ready = new CountDownLatch(threadCount);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threadCount);

        List<String> successes = Collections.synchronizedList(new ArrayList<>(total));
        AtomicInteger failures = new AtomicInteger();
        List<Throwable> unexpected = Collections.synchronizedList(new ArrayList<>());

        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        try {
            for (int t = 0; t < threadCount; t++) {
                final int threadIndex = t;
                executor.submit(() -> {
                    ready.countDown();
                    try {
                        start.await();
                        for (int i = 0; i < perThreadCount; i++) {
                            String idem = "stress-" + expectedStrategy() + "-" + threadIndex + "-" + i;
                            try {
                                AllocateResult result = allocationService.allocate(
                                        poolId,
                                        new CreateAllocationRequest(
                                                null, PREFIX_LENGTH, "stress", "concurrency", null),
                                        idem);
                                successes.add(result.allocation().cidr());
                            } catch (ApiException ex) {
                                if (ex.getStatus() == HttpStatus.UNPROCESSABLE_ENTITY
                                        || ex.getStatus() == HttpStatus.CONFLICT) {
                                    failures.incrementAndGet();
                                } else {
                                    unexpected.add(ex);
                                }
                            } catch (RuntimeException ex) {
                                unexpected.add(ex);
                            }
                        }
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        unexpected.add(ie);
                    } finally {
                        done.countDown();
                    }
                });
            }

            assertThat(ready.await(60, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            assertThat(done.await(10, TimeUnit.MINUTES)).isTrue();
        } finally {
            executor.shutdownNow();
        }

        assertThat(unexpected).as("unexpected errors").isEmpty();
        assertThat(successes).as("all requests should succeed for this pool sizing").hasSize(total);
        assertThat(failures.get()).isZero();

        Set<String> unique = new HashSet<>(successes);
        assertThat(unique).as("returned CIDRs must be unique").hasSize(total);

        assertThat(allocationRepository.countOccupying(poolId)).isEqualTo(total);
        assertThat(allocationRepository.countOverlappingLivePairs(poolId))
                .as("GiST / allocator invariant: zero overlapping live pairs")
                .isZero();
    }
}
