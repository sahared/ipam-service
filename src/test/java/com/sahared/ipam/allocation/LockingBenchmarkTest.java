package com.sahared.ipam.allocation;

import static org.assertj.core.api.Assertions.assertThat;

import com.sahared.ipam.IpamApplication;
import com.sahared.ipam.locking.LockStrategyType;
import com.sahared.ipam.pool.CreatePoolRequest;
import com.sahared.ipam.pool.Pool;
import com.sahared.ipam.pool.PoolService;
import com.sahared.ipam.support.PostgresTestcontainers;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * Lightweight custom timing harness (not JMH) comparing locking strategies under
 * low vs higher contention. Writes measured numbers under {@code target/}.
 *
 * <p>Run: {@code mvn -Dtest=LockingBenchmarkTest test}
 */
@Tag("benchmark")
class LockingBenchmarkTest {

    private static final int LOW_THREADS = 1;
    private static final int LOW_PER_THREAD = 200;
    /** Modest fan-in so optimistic (hot-pool) finishes; advisory/pessimistic are far faster. */
    private static final int HIGH_THREADS = 4;
    private static final int HIGH_PER_THREAD = 50;
    private static final int PREFIX = 30;

    @Test
    void compareStrategiesLowAndHighContention() throws Exception {
        PostgreSQLContainer<?> postgres = PostgresTestcontainers.container();

        List<String> lines = new ArrayList<>();
        lines.add("# Locking strategy benchmark (measured)");
        lines.add("Generated: " + Instant.now());
        lines.add("Postgres: " + postgres.getDockerImageName());
        lines.add("Pool: 10.40.0.0/16 allocate /" + PREFIX);
        lines.add("Low contention: " + LOW_THREADS + " thread × " + LOW_PER_THREAD + " allocs");
        lines.add("High contention: " + HIGH_THREADS + " threads × " + HIGH_PER_THREAD + " allocs");
        lines.add("");
        lines.add("| Strategy | Scenario | Threads | Allocations | Wall ms | Allocs/s | Failures | Overlaps |");
        lines.add("| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |");

        for (LockStrategyType strategy : LockStrategyType.values()) {
            BenchmarkRow low = runScenario(strategy, "low", LOW_THREADS, LOW_PER_THREAD, "10.40.0.0/16");
            BenchmarkRow high = runScenario(strategy, "high", HIGH_THREADS, HIGH_PER_THREAD, "10.41.0.0/16");
            lines.add(formatRow(low));
            lines.add(formatRow(high));

            assertThat(low.overlaps()).isZero();
            assertThat(high.overlaps()).isZero();
            assertThat(low.failures()).isZero();
            assertThat(high.failures()).isZero();
            assertThat(low.successes()).isEqualTo(LOW_THREADS * LOW_PER_THREAD);
            assertThat(high.successes()).isEqualTo(HIGH_THREADS * HIGH_PER_THREAD);
        }

        Path out = Path.of("target", "locking-benchmark-results.md");
        Files.createDirectories(out.getParent());
        Files.writeString(out, String.join("\n", lines) + "\n");
        System.out.println(String.join("\n", lines));
    }

    private static BenchmarkRow runScenario(
            LockStrategyType strategy,
            String scenario,
            int threads,
            int perThread,
            String poolCidr) throws Exception {
        PostgreSQLContainer<?> postgres = PostgresTestcontainers.container();

        Map<String, Object> props = new HashMap<>();
        props.put("spring.main.web-application-type", "none");
        props.put("spring.datasource.url", postgres.getJdbcUrl());
        props.put("spring.datasource.username", postgres.getUsername());
        props.put("spring.datasource.password", postgres.getPassword());
        props.put("spring.datasource.hikari.maximum-pool-size", "55");
        props.put("spring.datasource.hikari.connection-timeout", "60000");
        props.put("ipam.api-key", "bench-key");
        props.put("ipam.locking.strategy", strategy.name().toLowerCase(Locale.ROOT));
        props.put("ipam.locking.optimistic-max-retries", "128");

        SpringApplication app = new SpringApplication(IpamApplication.class);
        app.setWebApplicationType(WebApplicationType.NONE);
        // application.yml defaults must not win — addFirst beats file property sources.
        app.addInitializers(ctx -> ctx.getEnvironment()
                .getPropertySources()
                .addFirst(new MapPropertySource("locking-benchmark", props)));

        try (ConfigurableApplicationContext ctx = app.run()) {
            JdbcTemplate jdbc = ctx.getBean(JdbcTemplate.class);
            jdbc.execute("TRUNCATE allocation, pool CASCADE");

            PoolService pools = ctx.getBean(PoolService.class);
            AllocationService allocations = ctx.getBean(AllocationService.class);
            AllocationRepository repo = ctx.getBean(AllocationRepository.class);

            assertThat(allocations.lockStrategy().type()).isEqualTo(strategy);

            Pool pool = pools.create(new CreatePoolRequest(
                    "bench-" + strategy + "-" + scenario, poolCidr, null, 0));
            UUID poolId = pool.id();

            CountDownLatch ready = new CountDownLatch(threads);
            CountDownLatch start = new CountDownLatch(1);
            CountDownLatch done = new CountDownLatch(threads);
            AtomicInteger successes = new AtomicInteger();
            AtomicInteger failures = new AtomicInteger();

            ExecutorService executor = Executors.newFixedThreadPool(threads);
            long wallStartNs = 0L;
            try {
                for (int t = 0; t < threads; t++) {
                    final int threadIndex = t;
                    executor.submit(() -> {
                        ready.countDown();
                        try {
                            start.await();
                            for (int i = 0; i < perThread; i++) {
                                try {
                                    allocations.allocate(
                                            poolId,
                                            new CreateAllocationRequest(
                                                    null, PREFIX, "bench", scenario, null),
                                            "bench-" + strategy + "-" + scenario + "-" + threadIndex + "-" + i);
                                    successes.incrementAndGet();
                                } catch (RuntimeException ex) {
                                    failures.incrementAndGet();
                                }
                            }
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            failures.incrementAndGet();
                        } finally {
                            done.countDown();
                        }
                    });
                }
                assertThat(ready.await(60, TimeUnit.SECONDS)).isTrue();
                wallStartNs = System.nanoTime();
                start.countDown();
                assertThat(done.await(10, TimeUnit.MINUTES)).isTrue();
            } finally {
                executor.shutdownNow();
            }
            long wallMs = Duration.ofNanos(System.nanoTime() - wallStartNs).toMillis();
            int overlaps = repo.countOverlappingLivePairs(poolId);
            double rate = wallMs == 0 ? successes.get() : successes.get() * 1000.0 / wallMs;

            return new BenchmarkRow(
                    strategy.name().toLowerCase(Locale.ROOT),
                    scenario,
                    threads,
                    successes.get(),
                    wallMs,
                    rate,
                    failures.get(),
                    overlaps);
        }
    }

    private static String formatRow(BenchmarkRow row) {
        return String.format(
                Locale.ROOT,
                "| %s | %s | %d | %d | %d | %.1f | %d | %d |",
                row.strategy(),
                row.scenario(),
                row.threads(),
                row.successes(),
                row.wallMs(),
                row.allocsPerSec(),
                row.failures(),
                row.overlaps());
    }

    private record BenchmarkRow(
            String strategy,
            String scenario,
            int threads,
            int successes,
            long wallMs,
            double allocsPerSec,
            int failures,
            int overlaps) {
    }
}
