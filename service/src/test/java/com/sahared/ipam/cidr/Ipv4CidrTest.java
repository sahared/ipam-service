package com.sahared.ipam.cidr;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class Ipv4CidrTest {

    @ParameterizedTest
    @CsvSource({
            "10.0.0.0/8, 10.0.0.0, 10.255.255.255, 8, 16777216",
            "192.168.0.0/16, 192.168.0.0, 192.168.255.255, 16, 65536",
            "172.16.0.0/12, 172.16.0.0, 172.31.255.255, 12, 1048576",
            "0.0.0.0/0, 0.0.0.0, 255.255.255.255, 0, 4294967296",
            "255.255.255.255/32, 255.255.255.255, 255.255.255.255, 32, 1",
            "10.0.0.0/32, 10.0.0.0, 10.0.0.0, 32, 1",
            "10.0.0.0/30, 10.0.0.0, 10.0.0.3, 30, 4",
            "10.0.0.64/26, 10.0.0.64, 10.0.0.127, 26, 64"
    })
    void parse_computesNetworkBroadcastPrefixAndCount(
            String cidr,
            String network,
            String broadcast,
            int prefix,
            long count) {
        Ipv4Cidr block = Ipv4Cidr.parse(cidr);
        assertEquals(network, block.networkAddress().toString());
        assertEquals(broadcast, block.broadcastAddress().toString());
        assertEquals(prefix, block.prefixLength());
        assertEquals(count, block.addressCount());
        assertEquals(cidr, block.toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "10.0.0.1/8",
            "10.0.0.64/24",
            "192.168.1.1/24",
            "1.2.3.5/31",
            "10.0.1.0/23",
            "255.255.255.0/8"
    })
    void parse_rejectsHostBitsSet(String cidr) {
        assertThrows(InvalidCidrException.class, () -> Ipv4Cidr.parse(cidr));
    }

    @Test
    void parse_acceptsSlash32Hosts() {
        assertEquals("10.0.0.1/32", Ipv4Cidr.parse("10.0.0.1/32").toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "10.0.0.0",
            "10.0.0.0/",
            "10.0.0.0/33",
            "10.0.0.0/-1",
            "10.0.0.0/8/8",
            "/8",
            "10.0.0.256/8",
            "not-a-cidr",
            ""
    })
    void parse_rejectsMalformed(String cidr) {
        assertThrows(InvalidCidrException.class, () -> Ipv4Cidr.parse(cidr));
    }

    @Test
    void networkOf_clearsHostBits() {
        Ipv4Cidr block = Ipv4Cidr.networkOf(Ipv4Address.parse("10.1.2.3"), 16);
        assertEquals("10.1.0.0/16", block.toString());
    }

    @Test
    void contains_cidrAndIp() {
        Ipv4Cidr parent = Ipv4Cidr.parse("10.0.0.0/8");
        assertTrue(parent.contains(Ipv4Cidr.parse("10.1.2.0/24")));
        assertTrue(parent.contains(Ipv4Cidr.parse("10.0.0.0/8")));
        assertTrue(parent.contains(Ipv4Address.parse("10.255.255.255")));
        assertFalse(parent.contains(Ipv4Address.parse("11.0.0.0")));
        assertFalse(parent.contains(Ipv4Cidr.parse("11.0.0.0/8")));
        assertFalse(parent.contains(Ipv4Cidr.parse("0.0.0.0/0")));
    }

    @Test
    void contains_edgeSlash32AndSlash0() {
        Ipv4Cidr world = Ipv4Cidr.parse("0.0.0.0/0");
        assertTrue(world.contains(Ipv4Cidr.parse("255.255.255.255/32")));
        assertTrue(world.contains(Ipv4Address.parse("0.0.0.0")));

        Ipv4Cidr host = Ipv4Cidr.parse("203.0.113.5/32");
        assertTrue(host.contains(Ipv4Address.parse("203.0.113.5")));
        assertFalse(host.contains(Ipv4Address.parse("203.0.113.6")));
        assertTrue(host.contains(host));
    }

    @Test
    void overlaps_detectsPartialEqualAndNested() {
        Ipv4Cidr a = Ipv4Cidr.parse("10.0.0.0/24");
        Ipv4Cidr b = Ipv4Cidr.parse("10.0.0.128/25");
        Ipv4Cidr c = Ipv4Cidr.parse("10.0.1.0/24");
        Ipv4Cidr d = Ipv4Cidr.parse("10.0.0.0/24");

        assertTrue(a.overlaps(b));
        assertTrue(b.overlaps(a));
        assertTrue(a.overlaps(d));
        assertFalse(a.overlaps(c));
        assertFalse(c.overlaps(a));
    }

    @Test
    void overlaps_adjacentBlocksDoNotOverlap() {
        Ipv4Cidr left = Ipv4Cidr.parse("10.0.0.0/25");
        Ipv4Cidr right = Ipv4Cidr.parse("10.0.0.128/25");
        assertFalse(left.overlaps(right));
        assertEquals(Ipv4Address.parse("10.0.0.127"), left.broadcastAddress());
        assertEquals(Ipv4Address.parse("10.0.0.128"), right.networkAddress());
    }

    @Test
    void overlaps_acrossHighBitBoundary() {
        Ipv4Cidr low = Ipv4Cidr.parse("127.0.0.0/8");
        Ipv4Cidr high = Ipv4Cidr.parse("128.0.0.0/8");
        assertFalse(low.overlaps(high));
        assertTrue(Ipv4Cidr.parse("0.0.0.0/1").overlaps(low));
        assertTrue(Ipv4Cidr.parse("128.0.0.0/1").overlaps(high));
    }

    @ParameterizedTest
    @CsvSource({
            "10.0.0.0/24, 26, true",
            "10.0.0.0/24, 24, true",
            "10.0.0.0/24, 23, true",
            "10.0.0.64/26, 26, true",
            "10.0.0.0/32, 32, true"
    })
    void isAlignedFor_validNetworks(String cidr, int childPrefix, boolean expected) {
        assertEquals(expected, Ipv4Cidr.parse(cidr).isAlignedFor(childPrefix));
    }

    @Test
    void isAddressAligned_checksBlockBoundaries() {
        assertTrue(Ipv4Cidr.isAddressAligned(Ipv4Address.parse("10.0.0.0"), 26));
        assertTrue(Ipv4Cidr.isAddressAligned(Ipv4Address.parse("10.0.0.64"), 26));
        assertFalse(Ipv4Cidr.isAddressAligned(Ipv4Address.parse("10.0.0.32"), 26));
        assertTrue(Ipv4Cidr.isAddressAligned(Ipv4Address.parse("0.0.0.0"), 0));
        assertTrue(Ipv4Cidr.isAddressAligned(Ipv4Address.parse("255.255.255.255"), 32));
    }

    @Test
    void firstAlignedChild_returnsLowestFittingBlock() {
        Ipv4Cidr parent = Ipv4Cidr.parse("10.0.0.0/24");
        assertEquals(
                Optional.of(Ipv4Cidr.parse("10.0.0.0/26")),
                parent.firstAlignedChild(26));
        assertEquals(
                Optional.of(parent),
                parent.firstAlignedChild(24));
    }

    @Test
    void firstAlignedChild_handlesUnalignedParentStartViaCeil() {
        // Parent is aligned as /25 starting at .128; first /26 is .128
        Ipv4Cidr parent = Ipv4Cidr.parse("10.0.0.128/25");
        assertEquals(
                Optional.of(Ipv4Cidr.parse("10.0.0.128/26")),
                parent.firstAlignedChild(26));
        assertEquals(
                Optional.of(Ipv4Cidr.parse("10.0.0.192/26")),
                parent.firstAlignedChild(26).flatMap(c -> c.nextAlignedBlockInside(parent)));
    }

    @Test
    void firstAlignedChild_rejectsShorterChildPrefix() {
        assertThrows(
                InvalidCidrException.class,
                () -> Ipv4Cidr.parse("10.0.0.0/24").firstAlignedChild(16));
    }

    @Test
    void nextAlignedBlockInside_walksUntilLastBlock() {
        Ipv4Cidr parent = Ipv4Cidr.parse("10.0.0.0/24");
        Ipv4Cidr first = parent.firstAlignedChild(26).orElseThrow();
        Ipv4Cidr second = first.nextAlignedBlockInside(parent).orElseThrow();
        Ipv4Cidr third = second.nextAlignedBlockInside(parent).orElseThrow();
        Ipv4Cidr fourth = third.nextAlignedBlockInside(parent).orElseThrow();

        assertEquals("10.0.0.0/26", first.toString());
        assertEquals("10.0.0.64/26", second.toString());
        assertEquals("10.0.0.128/26", third.toString());
        assertEquals("10.0.0.192/26", fourth.toString());
        assertTrue(fourth.nextAlignedBlockInside(parent).isEmpty());
    }

    @Test
    void nextAlignedBlockInside_lastBlockInParent() {
        Ipv4Cidr parent = Ipv4Cidr.parse("10.0.0.0/30");
        Ipv4Cidr last = Ipv4Cidr.parse("10.0.0.2/31");
        assertTrue(parent.contains(last));
        assertTrue(last.nextAlignedBlockInside(parent).isEmpty());
    }

    @Test
    void nextAlignedBlockInside_overflowBoundaryAtEndOfAddressSpace() {
        Ipv4Cidr parent = Ipv4Cidr.parse("255.255.255.0/24");
        Ipv4Cidr last = Ipv4Cidr.parse("255.255.255.252/30");
        assertTrue(parent.contains(last));
        assertTrue(last.nextAlignedBlockInside(parent).isEmpty());

        Ipv4Cidr world = Ipv4Cidr.parse("0.0.0.0/0");
        Ipv4Cidr topHalf = Ipv4Cidr.parse("128.0.0.0/1");
        assertTrue(topHalf.nextAlignedBlockInside(world).isEmpty());
    }

    @Test
    void split_producesBuddyHalves() {
        Ipv4Cidr.BuddyPair halves = Ipv4Cidr.parse("10.0.0.0/24").split();
        assertEquals("10.0.0.0/25", halves.lower().toString());
        assertEquals("10.0.0.128/25", halves.upper().toString());
        assertFalse(halves.lower().overlaps(halves.upper()));
        assertTrue(Ipv4Cidr.parse("10.0.0.0/24").contains(halves.lower()));
        assertTrue(Ipv4Cidr.parse("10.0.0.0/24").contains(halves.upper()));
        assertEquals(
                Ipv4Cidr.parse("10.0.0.0/24").addressCount(),
                halves.lower().addressCount() + halves.upper().addressCount());
    }

    @Test
    void split_worksForSlash0AndSlash31() {
        Ipv4Cidr.BuddyPair world = Ipv4Cidr.parse("0.0.0.0/0").split();
        assertEquals("0.0.0.0/1", world.lower().toString());
        assertEquals("128.0.0.0/1", world.upper().toString());

        Ipv4Cidr.BuddyPair link = Ipv4Cidr.parse("10.0.0.0/31").split();
        assertEquals("10.0.0.0/32", link.lower().toString());
        assertEquals("10.0.0.1/32", link.upper().toString());
    }

    @Test
    void split_rejectsSlash32() {
        assertThrows(InvalidCidrException.class, () -> Ipv4Cidr.parse("10.0.0.1/32").split());
    }

    @Test
    void alignedChildren_enumeratesAllCandidates() {
        Ipv4Cidr parent = Ipv4Cidr.parse("10.0.0.0/28");
        List<String> children = parent.alignedChildren(30)
                .map(Ipv4Cidr::toString)
                .collect(Collectors.toList());
        assertEquals(
                List.of(
                        "10.0.0.0/30",
                        "10.0.0.4/30",
                        "10.0.0.8/30",
                        "10.0.0.12/30"),
                children);
    }

    @Test
    void alignedChildren_samePrefixReturnsSelfOnly() {
        Ipv4Cidr parent = Ipv4Cidr.parse("10.0.0.0/24");
        assertEquals(List.of(parent), parent.listAlignedChildren(24));
    }

    @Test
    void alignedChildren_slash32Parent() {
        Ipv4Cidr host = Ipv4Cidr.parse("10.0.0.5/32");
        assertEquals(List.of(host), host.listAlignedChildren(32));
        assertThrows(InvalidCidrException.class, () -> host.listAlignedChildren(31));
    }

    @Test
    void ceilAndFloorAligned() {
        assertEquals(
                Optional.of(Ipv4Address.parse("10.0.0.64")),
                Ipv4Cidr.ceilAligned(Ipv4Address.parse("10.0.0.33"), 26));
        assertEquals(
                Optional.of(Ipv4Address.parse("10.0.0.64")),
                Ipv4Cidr.ceilAligned(Ipv4Address.parse("10.0.0.64"), 26));
        assertEquals(
                Ipv4Address.parse("10.0.0.0"),
                Ipv4Cidr.floorAligned(Ipv4Address.parse("10.0.0.33"), 26));

        // Overflow: nothing aligned at/after 255.255.255.255 for /30 when start is .255
        assertEquals(
                Optional.empty(),
                Ipv4Cidr.ceilAligned(Ipv4Address.parse("255.255.255.255"), 30));
        assertEquals(
                Optional.of(Ipv4Address.parse("255.255.255.252")),
                Ipv4Cidr.ceilAligned(Ipv4Address.parse("255.255.255.252"), 30));
    }

    @Test
    void firstAlignedBlockInRange_gapWalkingPrimitive() {
        // Gap after 10.0.0.0/26 occupied → free from .64 to .256 (/24 end)
        Optional<Ipv4Cidr> first = Ipv4Cidr.firstAlignedBlockInRange(
                Ipv4Address.parse("10.0.0.64"),
                Ipv4Address.parse("10.0.1.0"),
                26);
        assertEquals(Optional.of(Ipv4Cidr.parse("10.0.0.64/26")), first);

        // Too small a gap for /26
        assertTrue(Ipv4Cidr.firstAlignedBlockInRange(
                Ipv4Address.parse("10.0.0.64"),
                Ipv4Address.parse("10.0.0.100"),
                26).isEmpty());

        // Misaligned gap start rounds up
        assertEquals(
                Optional.of(Ipv4Cidr.parse("10.0.0.64/26")),
                Ipv4Cidr.firstAlignedBlockInRange(
                        Ipv4Address.parse("10.0.0.33"),
                        Ipv4Address.parse("10.0.0.128"),
                        26));
    }

    @Test
    void alignedBlocksInRange_enumeratesUntilGapEnd() {
        List<String> blocks = Ipv4Cidr.alignedBlocksInRange(
                        Ipv4Address.parse("10.0.0.10"),
                        Ipv4Address.parse("10.0.0.200"),
                        26)
                .map(Ipv4Cidr::toString)
                .collect(Collectors.toList());
        assertEquals(
                List.of("10.0.0.64/26", "10.0.0.128/26"),
                blocks);
    }

    @Test
    void alignedBlocksInRange_emptyWhenNoFit() {
        assertEquals(
                0,
                Ipv4Cidr.alignedBlocksInRange(
                                Ipv4Address.parse("10.0.0.0"),
                                Ipv4Address.parse("10.0.0.0"),
                                24)
                        .count());
    }

    @Test
    void netmask_knownValues() {
        assertEquals("255.0.0.0", Ipv4Cidr.parse("10.0.0.0/8").netmask().toString());
        assertEquals("255.255.255.255", Ipv4Cidr.parse("1.2.3.4/32").netmask().toString());
        assertEquals("0.0.0.0", Ipv4Cidr.parse("0.0.0.0/0").netmask().toString());
        assertEquals("255.255.255.252", Ipv4Cidr.parse("10.0.0.0/30").netmask().toString());
    }

    @Test
    void compareTo_ordersByNetworkThenPrefix() {
        assertTrue(Ipv4Cidr.parse("10.0.0.0/16").compareTo(Ipv4Cidr.parse("10.1.0.0/16")) < 0);
        assertTrue(Ipv4Cidr.parse("10.0.0.0/16").compareTo(Ipv4Cidr.parse("10.0.0.0/24")) < 0);
        assertEquals(0, Ipv4Cidr.parse("10.0.0.0/8").compareTo(Ipv4Cidr.parse("10.0.0.0/8")));
    }

    @Test
    void prefixMask_edgeCases() {
        assertEquals(0, Ipv4Cidr.prefixMask(0));
        assertEquals(0xFFFF_FFFF, Ipv4Cidr.prefixMask(32));
        assertEquals(0xFFFF_FF00, Ipv4Cidr.prefixMask(24));
    }
}
