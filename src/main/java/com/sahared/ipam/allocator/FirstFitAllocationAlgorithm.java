package com.sahared.ipam.allocator;

import com.sahared.ipam.cidr.FirstFitGapWalker;
import com.sahared.ipam.cidr.Ipv4Cidr;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** First-fit gap walking (default allocate-by-size). */
public final class FirstFitAllocationAlgorithm implements AllocationAlgorithm {

    @Override
    public AllocatorStrategyType type() {
        return AllocatorStrategyType.FIRST_FIT;
    }

    @Override
    public Optional<Ipv4Cidr> findFree(
            Ipv4Cidr pool,
            List<Ipv4Cidr> occupied,
            int prefixLength,
            Set<Ipv4Cidr> skipped) {
        List<Ipv4Cidr> blocked = merge(occupied, skipped);
        return FirstFitGapWalker.findFirstFit(pool, blocked, prefixLength);
    }

    private static List<Ipv4Cidr> merge(List<Ipv4Cidr> occupied, Set<Ipv4Cidr> skipped) {
        if (skipped == null || skipped.isEmpty()) {
            return occupied;
        }
        List<Ipv4Cidr> merged = new ArrayList<>(occupied.size() + skipped.size());
        merged.addAll(occupied);
        merged.addAll(skipped);
        return merged;
    }
}
