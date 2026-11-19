package com.sahared.ipam.cidr;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;

/**
 * Property-based checks for CIDR invariants. Kept lightweight so they do not
 * dominate the unit-test suite.
 */
class Ipv4CidrPropertiesTest {

    @Property(tries = 200)
    void parse_roundTrips(@ForAll("alignedCidrs") Ipv4Cidr cidr) {
        assertEquals(cidr, Ipv4Cidr.parse(cidr.toString()));
    }

    @Property(tries = 200)
    void containsSelf(@ForAll("alignedCidrs") Ipv4Cidr cidr) {
        assertTrue(cidr.contains(cidr));
        assertTrue(cidr.contains(cidr.networkAddress()));
        assertTrue(cidr.contains(cidr.broadcastAddress()));
        assertTrue(cidr.overlaps(cidr));
    }

    @Property(tries = 100)
    void split_halvesCoverParentWithoutOverlap(@ForAll("splittableCidrs") Ipv4Cidr parent) {
        Ipv4Cidr.BuddyPair halves = parent.split();
        assertFalse(halves.lower().overlaps(halves.upper()));
        assertTrue(parent.contains(halves.lower()));
        assertTrue(parent.contains(halves.upper()));
        assertEquals(parent.addressCount(),
                halves.lower().addressCount() + halves.upper().addressCount());
        assertEquals(parent.networkAddress(), halves.lower().networkAddress());
        assertEquals(parent.broadcastAddress(), halves.upper().broadcastAddress());
    }

    @Property(tries = 100)
    void alignedChildren_areContainedAndNonOverlapping(
            @ForAll("parentsWithChildPrefix") CidrAndPrefix input) {
        Ipv4Cidr parent = input.cidr();
        int childPrefix = input.prefix();
        long expectedCount = parent.addressCount() / (1L << (32 - childPrefix));
        var children = parent.listAlignedChildren(childPrefix);
        assertEquals(expectedCount, children.size());
        for (int i = 0; i < children.size(); i++) {
            Ipv4Cidr child = children.get(i);
            assertTrue(parent.contains(child));
            assertEquals(childPrefix, child.prefixLength());
            assertTrue(child.isAlignedFor(childPrefix));
            if (i > 0) {
                assertFalse(children.get(i - 1).overlaps(child));
            }
        }
    }

    @Property(tries = 150)
    void overlaps_isSymmetric(@ForAll("alignedCidrs") Ipv4Cidr a, @ForAll("alignedCidrs") Ipv4Cidr b) {
        assertEquals(a.overlaps(b), b.overlaps(a));
    }

    @Property(tries = 100)
    void containmentImpliesOverlap(@ForAll("alignedCidrs") Ipv4Cidr a, @ForAll("alignedCidrs") Ipv4Cidr b) {
        if (a.contains(b) || b.contains(a)) {
            assertTrue(a.overlaps(b));
        }
    }

    @Provide
    Arbitrary<Ipv4Cidr> alignedCidrs() {
        return Combinators.combine(
                        Arbitraries.integers().between(0, 32),
                        Arbitraries.longs().between(0L, 0xFFFF_FFFFL))
                .as((prefix, raw) -> {
                    long blockSize = 1L << (32 - prefix);
                    long network = raw - (raw % blockSize);
                    return Ipv4Cidr.of(Ipv4Address.ofUnsignedLong(network), prefix);
                });
    }

    @Provide
    Arbitrary<Ipv4Cidr> splittableCidrs() {
        return Combinators.combine(
                        Arbitraries.integers().between(0, 31),
                        Arbitraries.longs().between(0L, 0xFFFF_FFFFL))
                .as((prefix, raw) -> {
                    long blockSize = 1L << (32 - prefix);
                    long network = raw - (raw % blockSize);
                    return Ipv4Cidr.of(Ipv4Address.ofUnsignedLong(network), prefix);
                });
    }

    @Provide
    Arbitrary<CidrAndPrefix> parentsWithChildPrefix() {
        return Combinators.combine(
                        Arbitraries.integers().between(16, 28),
                        Arbitraries.longs().between(0L, 0xFFFF_FFFFL),
                        Arbitraries.integers().between(0, 6))
                .as((prefix, raw, extra) -> {
                    int childPrefix = Math.min(32, prefix + extra);
                    long blockSize = 1L << (32 - prefix);
                    long network = raw - (raw % blockSize);
                    // Keep enumeration small: parent not larger than /16 with small child delta.
                    return new CidrAndPrefix(
                            Ipv4Cidr.of(Ipv4Address.ofUnsignedLong(network), prefix),
                            childPrefix);
                });
    }

    record CidrAndPrefix(Ipv4Cidr cidr, int prefix) {}
}
