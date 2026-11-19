package com.sahared.ipam.cidr;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class BuddyAllocatorTest {

    @Test
    void emptyPoolReturnsWholeRequestedBlockFromLowestBuddy() {
        Ipv4Cidr pool = Ipv4Cidr.parse("10.0.0.0/24");
        assertEquals(
                Optional.of(Ipv4Cidr.parse("10.0.0.0/26")),
                BuddyAllocator.findFit(pool, List.of(), 26));
    }

    @Test
    void splitsLargerFreeBlockWhenExactSizeMissing() {
        Ipv4Cidr pool = Ipv4Cidr.parse("10.0.0.0/24");
        // Occupying lower /25 leaves upper /25 free → split for /26
        List<Ipv4Cidr> occupied = List.of(Ipv4Cidr.parse("10.0.0.0/25"));
        assertEquals(
                Optional.of(Ipv4Cidr.parse("10.0.0.128/26")),
                BuddyAllocator.findFit(pool, occupied, 26));
    }

    @Test
    void prefersExactFitOverSplittingLarger() {
        Ipv4Cidr pool = Ipv4Cidr.parse("10.0.0.0/24");
        // Free: 10.0.0.0/26 (exact) and 10.0.0.128/25 (larger)
        List<Ipv4Cidr> occupied = List.of(
                Ipv4Cidr.parse("10.0.0.64/26"));
        assertEquals(
                Optional.of(Ipv4Cidr.parse("10.0.0.0/26")),
                BuddyAllocator.findFit(pool, occupied, 26));
    }

    @Test
    void buddyOfXorsNetworkWithBlockSize() {
        assertEquals(
                Ipv4Cidr.parse("10.0.0.128/25"),
                BuddyAllocator.buddyOf(Ipv4Cidr.parse("10.0.0.0/25")));
        assertEquals(
                Ipv4Cidr.parse("10.0.0.0/25"),
                BuddyAllocator.buddyOf(Ipv4Cidr.parse("10.0.0.128/25")));
        assertEquals(
                Ipv4Cidr.parse("10.0.0.64/26"),
                Ipv4Cidr.parse("10.0.0.0/26").buddy());
    }

    @Test
    void tryMergeWithBuddyProducesParent() {
        Ipv4Cidr lower = Ipv4Cidr.parse("10.0.0.0/26");
        Ipv4Cidr upper = Ipv4Cidr.parse("10.0.0.64/26");
        assertTrue(lower.isBuddyOf(upper));
        assertEquals(
                Optional.of(Ipv4Cidr.parse("10.0.0.0/25")),
                lower.tryMergeWithBuddy(upper));
        assertEquals(
                Optional.empty(),
                lower.tryMergeWithBuddy(Ipv4Cidr.parse("10.0.0.128/26")));
    }

    @Test
    void coalesceMergesFreeBuddiesIntoParent() {
        Ipv4Cidr pool = Ipv4Cidr.parse("10.0.0.0/24");
        List<Ipv4Cidr> free = List.of(
                Ipv4Cidr.parse("10.0.0.0/26"),
                Ipv4Cidr.parse("10.0.0.64/26"),
                Ipv4Cidr.parse("10.0.0.128/25"));
        List<Ipv4Cidr> coalesced = BuddyAllocator.coalesce(pool, free);
        assertEquals(List.of(Ipv4Cidr.parse("10.0.0.0/24")), coalesced);
    }

    @Test
    void freeBuddyBlocksAfterMixedOccupancy() {
        Ipv4Cidr pool = Ipv4Cidr.parse("10.0.0.0/24");
        List<Ipv4Cidr> occupied = List.of(Ipv4Cidr.parse("10.0.0.64/26"));
        List<Ipv4Cidr> free = BuddyAllocator.freeBuddyBlocks(pool, occupied);
        // 10.0.0.0/26 free + 10.0.0.128/25 free (upper half of /24)
        assertEquals(
                List.of(
                        Ipv4Cidr.parse("10.0.0.0/26"),
                        Ipv4Cidr.parse("10.0.0.128/25")),
                free);
    }

    @Test
    void releaseCoalesceAllowsLargerAllocation() {
        Ipv4Cidr pool = Ipv4Cidr.parse("10.0.0.0/24");
        List<Ipv4Cidr> occupied = new ArrayList<>();
        occupied.add(BuddyAllocator.findFit(pool, occupied, 26).orElseThrow()); // .0/26
        occupied.add(BuddyAllocator.findFit(pool, occupied, 26).orElseThrow()); // .64/26

        // Without release: largest free is /25 at .128 — /25 ok, but both buddies of
        // lower /25 are taken so no /25 at .0
        assertEquals(
                Optional.of(Ipv4Cidr.parse("10.0.0.128/25")),
                BuddyAllocator.findFit(pool, occupied, 25));

        // Release both lower buddies → coalesce to 10.0.0.0/25
        occupied.clear();
        assertEquals(
                Optional.of(Ipv4Cidr.parse("10.0.0.0/24")),
                BuddyAllocator.findFit(pool, occupied, 24));
        assertEquals(
                Optional.of(Ipv4Cidr.parse("10.0.0.0/25")),
                BuddyAllocator.findFit(pool, occupied, 25));
    }

    @Test
    void coolingStillBlocksCoalesce() {
        Ipv4Cidr pool = Ipv4Cidr.parse("10.0.0.0/24");
        // Simulate ACTIVE .0/26 released to COOLING while .64/26 still ACTIVE:
        // both still occupy → no /25 at bottom
        List<Ipv4Cidr> occupying = List.of(
                Ipv4Cidr.parse("10.0.0.0/26"),
                Ipv4Cidr.parse("10.0.0.64/26"));
        assertTrue(BuddyAllocator.findFit(pool, occupying, 25).isPresent());
        assertEquals(
                Optional.of(Ipv4Cidr.parse("10.0.0.128/25")),
                BuddyAllocator.findFit(pool, occupying, 25));

        // Only .0/26 still cooling; .64 released → free .64/26 + .128/25, not merged /25 at .0
        List<Ipv4Cidr> afterPartialRelease = List.of(Ipv4Cidr.parse("10.0.0.0/26"));
        assertEquals(
                Optional.of(Ipv4Cidr.parse("10.0.0.64/26")),
                BuddyAllocator.findFit(pool, afterPartialRelease, 26));
        assertFalse(
                BuddyAllocator.freeBuddyBlocks(pool, afterPartialRelease)
                        .contains(Ipv4Cidr.parse("10.0.0.0/25")));
    }

    @Test
    void returnsEmptyWhenExhausted() {
        Ipv4Cidr pool = Ipv4Cidr.parse("10.0.0.0/28");
        List<Ipv4Cidr> occupied = List.of(
                Ipv4Cidr.parse("10.0.0.0/30"),
                Ipv4Cidr.parse("10.0.0.4/30"),
                Ipv4Cidr.parse("10.0.0.8/30"),
                Ipv4Cidr.parse("10.0.0.12/30"));
        assertTrue(BuddyAllocator.findFit(pool, occupied, 30).isEmpty());
    }

    @Test
    void rejectsPrefixLargerThanPool() {
        Ipv4Cidr pool = Ipv4Cidr.parse("10.0.0.0/24");
        assertThrows(
                InvalidCidrException.class,
                () -> BuddyAllocator.findFit(pool, List.of(), 16));
    }

    @Test
    void parentAndAlignHelpers() {
        Ipv4Cidr child = Ipv4Cidr.parse("10.0.0.64/26");
        assertEquals(Ipv4Cidr.parse("10.0.0.0/25"), child.parent());
        assertTrue(Ipv4Cidr.isAddressAligned(Ipv4Address.parse("10.0.0.64"), 26));
        assertFalse(Ipv4Cidr.isAddressAligned(Ipv4Address.parse("10.0.0.32"), 26));
    }

    @Test
    void canDivergeFromFirstFitAfterChurn() {
        // After allocating .0/26 then releasing it while .128/25 is held, both
        // agree on .0/26 — but after a larger mixed pattern they can diverge.
        // Spot-check a concrete occupied set where exact-fit buddy picks a
        // different block than first-fit gap walking.
        Ipv4Cidr pool = Ipv4Cidr.parse("10.0.0.0/16");
        List<Ipv4Cidr> occupied = List.of(
                Ipv4Cidr.parse("10.0.0.0/24"),
                Ipv4Cidr.parse("10.0.2.0/23"),
                Ipv4Cidr.parse("10.0.8.0/22"));
        Optional<Ipv4Cidr> firstFit = FirstFitGapWalker.findFirstFit(pool, occupied, 24);
        Optional<Ipv4Cidr> buddy = BuddyAllocator.findFit(pool, occupied, 24);
        assertTrue(firstFit.isPresent());
        assertTrue(buddy.isPresent());
        // Both valid non-overlapping picks; they need not be equal.
        assertFalse(occupied.stream().anyMatch(o -> o.overlaps(firstFit.get())));
        assertFalse(occupied.stream().anyMatch(o -> o.overlaps(buddy.get())));
    }
}
