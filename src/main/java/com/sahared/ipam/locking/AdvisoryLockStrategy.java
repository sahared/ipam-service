package com.sahared.ipam.locking;

import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

/**
 * Per-pool {@code pg_advisory_xact_lock(k1, k2)} — NetBox-style serialization
 * without locking the pool row. Auto-releases on commit/rollback.
 */
public final class AdvisoryLockStrategy implements AllocationLockStrategy {

    private final NamedParameterJdbcTemplate jdbc;

    public AdvisoryLockStrategy(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public LockStrategyType type() {
        return LockStrategyType.ADVISORY;
    }

    @Override
    public <T> T withPoolLock(UUID poolId, Supplier<T> work) {
        jdbc.queryForObject(
                "SELECT pg_advisory_xact_lock(:k1, :k2)",
                new MapSqlParameterSource()
                        .addValue("k1", poolLockKey1(poolId))
                        .addValue("k2", poolLockKey2(poolId)),
                (rs, rowNum) -> Boolean.TRUE);
        return work.get();
    }

    /** Stable int pair derived from the pool UUID (most/least significant bits). */
    static int poolLockKey1(UUID poolId) {
        return (int) (poolId.getMostSignificantBits() ^ (poolId.getMostSignificantBits() >>> 32));
    }

    static int poolLockKey2(UUID poolId) {
        return (int) (poolId.getLeastSignificantBits() ^ (poolId.getLeastSignificantBits() >>> 32));
    }
}
