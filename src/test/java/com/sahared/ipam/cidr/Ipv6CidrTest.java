package com.sahared.ipam.cidr;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigInteger;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class Ipv6CidrTest {

    @ParameterizedTest
    @CsvSource({
            "2001:db8::/32, 2001:db8::, 2001:db8:ffff:ffff:ffff:ffff:ffff:ffff, 32",
            "fd00::/8, fd00::, fdff:ffff:ffff:ffff:ffff:ffff:ffff:ffff, 8",
            "2001:db8:1::/64, 2001:db8:1::, 2001:db8:1:0:ffff:ffff:ffff:ffff, 64",
            "::/0, ::, ffff:ffff:ffff:ffff:ffff:ffff:ffff:ffff, 0",
            "2001:db8::1/128, 2001:db8::1, 2001:db8::1, 128"
    })
    void parse_computesNetworkBroadcastAndPrefix(
            String cidr, String network, String broadcast, int prefix) {
        Ipv6Cidr block = Ipv6Cidr.parse(cidr);
        assertEquals(network, block.networkAddress().toString());
        assertEquals(broadcast, block.broadcastAddress().toString());
        assertEquals(prefix, block.prefixLength());
        assertEquals(cidr, block.toString());
        assertEquals(
                BigInteger.ONE.shiftLeft(128 - prefix),
                block.addressCount());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "2001:db8::1/32",
            "2001:db8:1:1::/48",
            "fd00::1/8",
            "2001:db8::1/64"
    })
    void parse_rejectsHostBitsSet(String cidr) {
        assertThrows(InvalidCidrException.class, () -> Ipv6Cidr.parse(cidr));
    }

    @Test
    void parse_acceptsAlignedSlash48() {
        assertEquals("2001:db8:1::/48", Ipv6Cidr.parse("2001:db8:1::/48").toString());
    }

    @Test
    void parse_rejectsUnalignedSlash48() {
        // Fourth hextet non-zero with /48
        assertThrows(InvalidCidrException.class, () -> Ipv6Cidr.parse("2001:db8:1:1::/48"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "2001:db8::",
            "2001:db8::/",
            "2001:db8::/129",
            "2001:db8::/-1",
            "/64",
            "10.0.0.0/24",
            "not-a-cidr",
            ""
    })
    void parse_rejectsMalformed(String cidr) {
        assertThrows(InvalidCidrException.class, () -> Ipv6Cidr.parse(cidr));
    }

    @Test
    void containsAndOverlaps() {
        Ipv6Cidr parent = Ipv6Cidr.parse("2001:db8::/32");
        Ipv6Cidr child = Ipv6Cidr.parse("2001:db8:1::/48");
        Ipv6Cidr other = Ipv6Cidr.parse("2001:db9::/32");
        assertTrue(parent.contains(child));
        assertTrue(parent.contains(Ipv6Address.parse("2001:db8:abcd::1")));
        assertFalse(parent.contains(other));
        assertTrue(parent.overlaps(child));
        assertFalse(parent.overlaps(other));
    }

    @Test
    void firstAlignedChildAndNext() {
        Ipv6Cidr pool = Ipv6Cidr.parse("2001:db8::/48");
        Optional<Ipv6Cidr> first = pool.firstAlignedChild(64);
        assertEquals(Optional.of(Ipv6Cidr.parse("2001:db8::/64")), first);
        Optional<Ipv6Cidr> next = first.get().nextAlignedBlockInside(pool);
        assertEquals(Optional.of(Ipv6Cidr.parse("2001:db8:0:1::/64")), next);
    }

    @Test
    void splitBuddyParent() {
        Ipv6Cidr block = Ipv6Cidr.parse("2001:db8::/64");
        Ipv6Cidr.BuddyPair halves = block.split();
        assertEquals(Ipv6Cidr.parse("2001:db8::/65"), halves.lower());
        assertEquals(Ipv6Cidr.parse("2001:db8:0:0:8000::/65"), halves.upper());
        assertEquals(halves.upper(), halves.lower().buddy());
        assertEquals(block, halves.lower().parent());
        assertTrue(halves.lower().isBuddyOf(halves.upper()));
        assertEquals(Optional.of(block), halves.lower().tryMergeWithBuddy(halves.upper()));
    }

    @Test
    void listAlignedChildrenRefusesHugeMaterialization() {
        Ipv6Cidr pool = Ipv6Cidr.parse("2001:db8::/32");
        InvalidCidrException ex = assertThrows(
                InvalidCidrException.class,
                () -> pool.listAlignedChildren(64));
        assertTrue(ex.getMessage().contains("Refusing to materialize"));
    }

    @Test
    void listAlignedChildrenAllowsSmallSets() {
        Ipv6Cidr pool = Ipv6Cidr.parse("2001:db8::/62");
        List<Ipv6Cidr> children = pool.listAlignedChildren(64);
        assertEquals(4, children.size());
        assertEquals(Ipv6Cidr.parse("2001:db8::/64"), children.get(0));
        assertEquals(Ipv6Cidr.parse("2001:db8:0:3::/64"), children.get(3));
    }

    @Test
    void firstFitGapWalkerIpv6() {
        Ipv6Cidr pool = Ipv6Cidr.parse("2001:db8:1::/48");
        Optional<Ipv6Cidr> first = FirstFitGapWalker.findFirstFit(pool, List.of(), 64);
        assertEquals(Optional.of(Ipv6Cidr.parse("2001:db8:1::/64")), first);

        Optional<Ipv6Cidr> second = FirstFitGapWalker.findFirstFit(
                pool, List.of(Ipv6Cidr.parse("2001:db8:1::/64")), 64);
        assertEquals(Optional.of(Ipv6Cidr.parse("2001:db8:1:1::/64")), second);
    }

    @Test
    void buddyAllocatorIpv6() {
        Ipv6Cidr pool = Ipv6Cidr.parse("2001:db8:1::/56");
        assertEquals(
                Optional.of(Ipv6Cidr.parse("2001:db8:1::/64")),
                BuddyAllocator.findFit(pool, List.of(), 64));

        List<Ipv6Cidr> occupied = List.of(Ipv6Cidr.parse("2001:db8:1::/64"));
        // After carving the lowest /64, buddy returns its sibling 2001:db8:1:1::/64
        assertEquals(
                Optional.of(Ipv6Cidr.parse("2001:db8:1:1::/64")),
                BuddyAllocator.findFit(pool, occupied, 64));
    }
}
