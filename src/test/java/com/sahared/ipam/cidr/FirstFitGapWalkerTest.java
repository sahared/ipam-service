package com.sahared.ipam.cidr;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class FirstFitGapWalkerTest {

    @Test
    void emptyPoolReturnsFirstAlignedBlock() {
        Ipv4Cidr pool = Ipv4Cidr.parse("10.0.0.0/24");
        Optional<Ipv4Cidr> fit = FirstFitGapWalker.findFirstFit(pool, List.of(), 26);
        assertEquals(Optional.of(Ipv4Cidr.parse("10.0.0.0/26")), fit);
    }

    @Test
    void skipsOccupiedAndTakesNextGap() {
        Ipv4Cidr pool = Ipv4Cidr.parse("10.0.0.0/24");
        List<Ipv4Cidr> occupied = List.of(Ipv4Cidr.parse("10.0.0.0/26"));
        Optional<Ipv4Cidr> fit = FirstFitGapWalker.findFirstFit(pool, occupied, 26);
        assertEquals(Optional.of(Ipv4Cidr.parse("10.0.0.64/26")), fit);
    }

    @Test
    void alignsMisalignedGapStart() {
        // Occupied middle leaves gap [10.0.0.10, 10.0.0.64); /28 needs align to .16
        Ipv4Cidr pool = Ipv4Cidr.parse("10.0.0.0/24");
        List<Ipv4Cidr> occupied = List.of(
                Ipv4Cidr.parse("10.0.0.0/29"),   // .0–.7
                Ipv4Cidr.parse("10.0.0.64/26")); // .64–.127
        // Free after /29: start .8 → ceil to /28 = .16
        Optional<Ipv4Cidr> fit = FirstFitGapWalker.findFirstFit(pool, occupied, 28);
        assertEquals(Optional.of(Ipv4Cidr.parse("10.0.0.16/28")), fit);
    }

    @Test
    void returnsEmptyWhenExhausted() {
        Ipv4Cidr pool = Ipv4Cidr.parse("10.0.0.0/28");
        List<Ipv4Cidr> occupied = List.of(
                Ipv4Cidr.parse("10.0.0.0/30"),
                Ipv4Cidr.parse("10.0.0.4/30"),
                Ipv4Cidr.parse("10.0.0.8/30"),
                Ipv4Cidr.parse("10.0.0.12/30"));
        assertTrue(FirstFitGapWalker.findFirstFit(pool, occupied, 30).isEmpty());
    }

    @Test
    void holeBetweenBlocksIsPreferredOverLaterSpace() {
        Ipv4Cidr pool = Ipv4Cidr.parse("10.0.0.0/24");
        List<Ipv4Cidr> occupied = List.of(
                Ipv4Cidr.parse("10.0.0.0/26"),
                Ipv4Cidr.parse("10.0.0.128/26"));
        // Gap .64–.128 fits /26 first
        assertEquals(
                Optional.of(Ipv4Cidr.parse("10.0.0.64/26")),
                FirstFitGapWalker.findFirstFit(pool, occupied, 26));
    }

    @Test
    void rejectsPrefixLargerThanPool() {
        Ipv4Cidr pool = Ipv4Cidr.parse("10.0.0.0/24");
        assertThrows(
                InvalidCidrException.class,
                () -> FirstFitGapWalker.findFirstFit(pool, List.of(), 16));
    }

    @Test
    void freeRangesReportsGaps() {
        Ipv4Cidr pool = Ipv4Cidr.parse("10.0.0.0/24");
        List<Ipv4Cidr> occupied = List.of(Ipv4Cidr.parse("10.0.0.64/26"));
        List<FirstFitGapWalker.FreeRange> ranges = FirstFitGapWalker.freeRanges(pool, occupied);
        assertEquals(2, ranges.size());
        assertEquals(Ipv4Address.parse("10.0.0.0"), ranges.get(0).start());
        assertEquals(Optional.of(Ipv4Address.parse("10.0.0.64")), ranges.get(0).endExclusive());
        assertEquals(64L, ranges.get(0).addressCount());
        assertEquals(Ipv4Address.parse("10.0.0.128"), ranges.get(1).start());
        assertEquals(Optional.of(Ipv4Address.parse("10.0.1.0")), ranges.get(1).endExclusive());
        assertEquals(128L, ranges.get(1).addressCount());
    }

    @Test
    void freeRangesEmptyWhenFullyOccupied() {
        Ipv4Cidr pool = Ipv4Cidr.parse("10.0.0.0/30");
        List<Ipv4Cidr> occupied = List.of(Ipv4Cidr.parse("10.0.0.0/30"));
        assertTrue(FirstFitGapWalker.freeRanges(pool, occupied).isEmpty());
    }
}
