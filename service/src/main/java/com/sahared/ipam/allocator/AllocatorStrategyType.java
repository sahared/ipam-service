package com.sahared.ipam.allocator;

import java.util.Locale;

/**
 * Pluggable allocate-by-size algorithms. GiST EXCLUDE remains the hard
 * non-overlap safety net regardless of strategy.
 */
public enum AllocatorStrategyType {
    /** First aligned free gap (Week 3 default). */
    FIRST_FIT,
    /** Power-of-two buddy splits / merges. */
    BUDDY;

    public static AllocatorStrategyType from(String raw) {
        if (raw == null || raw.isBlank()) {
            return FIRST_FIT;
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT).replace('-', '_');
        return AllocatorStrategyType.valueOf(normalized);
    }

    /** Config / metrics tag form ({@code first-fit}, {@code buddy}). */
    public String configValue() {
        return name().toLowerCase(Locale.ROOT).replace('_', '-');
    }
}
