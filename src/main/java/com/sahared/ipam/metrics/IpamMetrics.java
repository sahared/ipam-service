package com.sahared.ipam.metrics;

import com.sahared.ipam.allocator.AllocatorStrategyType;
import com.sahared.ipam.locking.LockStrategyType;
import com.sahared.ipam.utilization.PoolUtilization;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Micrometer façade for allocation latency/counts and pool utilization gauges.
 * Utilization above {@link #ALERT_THRESHOLD_PERCENT} increments a counter and logs.
 */
@Component
public class IpamMetrics {

    public static final double ALERT_THRESHOLD_PERCENT = 80.0;

    private static final Logger log = LoggerFactory.getLogger(IpamMetrics.class);

    private final MeterRegistry registry;
    private final LockStrategyType lockStrategy;
    private final AllocatorStrategyType allocatorStrategy;
    private final Counter highUtilizationAlerts;
    private final Map<UUID, AtomicReference<Double>> utilizationGauges = new ConcurrentHashMap<>();
    private final Map<UUID, AtomicReference<Double>> fragmentationGauges = new ConcurrentHashMap<>();
    private final Map<UUID, Boolean> alertLatched = new ConcurrentHashMap<>();

    public IpamMetrics(
            MeterRegistry registry,
            LockStrategyType lockStrategy,
            AllocatorStrategyType allocatorStrategy) {
        this.registry = registry;
        this.lockStrategy = lockStrategy;
        this.allocatorStrategy = allocatorStrategy;
        this.highUtilizationAlerts = Counter.builder("ipam.pool.utilization.high")
                .description("Times a pool crossed the " + ALERT_THRESHOLD_PERCENT
                        + "% utilization alert threshold")
                .register(registry);
        Counter.builder("ipam.allocation")
                .tag("strategy", lockStrategy.name().toLowerCase())
                .tag("allocator", allocatorStrategy.configValue())
                .tag("outcome", "init")
                .register(registry)
                .increment(0);
    }

    public void recordAllocationSuccess(long nanos, boolean replayed) {
        String outcome = replayed ? "replay" : "created";
        Timer.builder("ipam.allocation.latency")
                .description("Allocate request latency")
                .tag("strategy", strategyTag())
                .tag("allocator", allocatorTag())
                .tag("outcome", outcome)
                .register(registry)
                .record(nanos, TimeUnit.NANOSECONDS);
        Counter.builder("ipam.allocation")
                .description("Allocate request count")
                .tag("strategy", strategyTag())
                .tag("allocator", allocatorTag())
                .tag("outcome", outcome)
                .register(registry)
                .increment();
    }

    public void recordAllocationFailure(long nanos, String reason) {
        Timer.builder("ipam.allocation.latency")
                .description("Allocate request latency")
                .tag("strategy", strategyTag())
                .tag("allocator", allocatorTag())
                .tag("outcome", "error")
                .register(registry)
                .record(nanos, TimeUnit.NANOSECONDS);
        Counter.builder("ipam.allocation")
                .description("Allocate request count")
                .tag("strategy", strategyTag())
                .tag("allocator", allocatorTag())
                .tag("outcome", "error")
                .tag("reason", sanitize(reason))
                .register(registry)
                .increment();
    }

    public void recordRelease() {
        Counter.builder("ipam.allocation.release")
                .description("Successful allocation releases")
                .tag("strategy", strategyTag())
                .tag("allocator", allocatorTag())
                .register(registry)
                .increment();
    }

    /**
     * Updates per-pool utilization / fragmentation gauges and emits a one-shot
     * high-utilization signal when crossing {@link #ALERT_THRESHOLD_PERCENT}.
     */
    public void observeUtilization(UUID poolId, String poolCidr, PoolUtilization util) {
        String poolTag = poolId.toString();
        AtomicReference<Double> utilRef = utilizationGauges.computeIfAbsent(poolId, id -> {
            AtomicReference<Double> ref = new AtomicReference<>(0.0);
            registry.gauge(
                    "ipam.pool.utilization.percent",
                    io.micrometer.core.instrument.Tags.of("pool_id", poolTag),
                    ref,
                    AtomicReference::get);
            return ref;
        });
        utilRef.set(util.utilizationPercent());

        AtomicReference<Double> fragRef = fragmentationGauges.computeIfAbsent(poolId, id -> {
            AtomicReference<Double> ref = new AtomicReference<>(0.0);
            registry.gauge(
                    "ipam.pool.fragmentation.index",
                    io.micrometer.core.instrument.Tags.of("pool_id", poolTag),
                    ref,
                    AtomicReference::get);
            return ref;
        });
        fragRef.set(util.fragmentationIndex());

        boolean high = util.aboveThreshold(ALERT_THRESHOLD_PERCENT);
        if (high) {
            boolean firstCrossing = !Boolean.TRUE.equals(alertLatched.put(poolId, true));
            if (firstCrossing) {
                highUtilizationAlerts.increment();
                log.warn(
                        "IPAM_UTILIZATION_ALERT poolId={} cidr={} utilizationPercent={} "
                                + "threshold={} freeAddresses={} largestFreeBlock={}",
                        poolId,
                        poolCidr,
                        util.utilizationPercent(),
                        ALERT_THRESHOLD_PERCENT,
                        util.freeAddressCount(),
                        util.largestFreeBlockCidr());
            }
        } else {
            alertLatched.put(poolId, false);
        }
    }

    private String strategyTag() {
        return lockStrategy.name().toLowerCase();
    }

    private String allocatorTag() {
        return allocatorStrategy.configValue();
    }

    private static String sanitize(String reason) {
        if (reason == null || reason.isBlank()) {
            return "unknown";
        }
        return reason.trim().toLowerCase().replaceAll("[^a-z0-9_-]", "_");
    }
}
