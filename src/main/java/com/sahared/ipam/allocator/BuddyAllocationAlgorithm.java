package com.sahared.ipam.allocator;

import com.sahared.ipam.cidr.BuddyAllocator;
import com.sahared.ipam.cidr.Ipv4Cidr;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Buddy allocate-by-size: power-of-two splits from free buddy blocks.
 * Free-buddy coalesce happens when rebuilding after RELEASED space (cooldown
 * expired); COOLING rows still occupy and block merges.
 */
public final class BuddyAllocationAlgorithm implements AllocationAlgorithm {

    @Override
    public AllocatorStrategyType type() {
        return AllocatorStrategyType.BUDDY;
    }

    @Override
    public Optional<Ipv4Cidr> findFree(
            Ipv4Cidr pool,
            List<Ipv4Cidr> occupied,
            int prefixLength,
            Set<Ipv4Cidr> skipped) {
        List<Ipv4Cidr> blocked = merge(occupied, skipped);
        return BuddyAllocator.findFit(pool, blocked, prefixLength);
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
