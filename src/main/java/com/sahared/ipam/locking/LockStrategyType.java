package com.sahared.ipam.locking;

import java.util.Locale;

/**
 * Pluggable pool-allocation lock strategies. GiST EXCLUDE remains the hard
 * non-overlap safety net for every strategy.
 */
public enum LockStrategyType {
    /** {@code pg_advisory_xact_lock} hashed from pool id (production default). */
    ADVISORY,
    /** {@code SELECT … FOR UPDATE} on the pool row. */
    PESSIMISTIC,
    /** No pre-lock; retry next first-fit candidate on GiST {@code 23P01}. */
    OPTIMISTIC;

    public static LockStrategyType from(String raw) {
        if (raw == null || raw.isBlank()) {
            return ADVISORY;
        }
        return LockStrategyType.valueOf(raw.trim().toUpperCase(Locale.ROOT));
    }
}
