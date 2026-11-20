package com.sahared.ipam.allocator;

import com.sahared.ipam.cidr.BuddyAllocator;
import com.sahared.ipam.cidr.Ipv4Cidr;
import com.sahared.ipam.cidr.Ipv6Cidr;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Buddy allocate-by-size: power-of-two splits from free buddy blocks.
 * Free-buddy coalesce happens when rebuilding after RELEASED space (cooldown
 * expired); COOLING rows still occupy and block merges. Works for IPv4 and IPv6.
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
        return BuddyAllocator.findFit(pool, merge(occupied, skipped), prefixLength);
    }

    @Override
    public Optional<Ipv6Cidr> findFree(
            Ipv6Cidr pool,
            List<Ipv6Cidr> occupied,
            int prefixLength,
            Set<Ipv6Cidr> skipped) {
        return BuddyAllocator.findFit(pool, merge(occupied, skipped), prefixLength);
    }

    private static <T> List<T> merge(List<T> occupied, Set<T> skipped) {
        if (skipped == null || skipped.isEmpty()) {
            return occupied;
        }
        List<T> merged = new ArrayList<>(occupied.size() + skipped.size());
        merged.addAll(occupied);
        merged.addAll(skipped);
        return merged;
    }
}
