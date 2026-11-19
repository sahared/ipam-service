package com.sahared.ipam.cidr;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class Ipv4AddressTest {

    @ParameterizedTest
    @CsvSource({
            "0.0.0.0, 0",
            "10.0.0.1, 167772161",
            "192.168.1.1, 3232235777",
            "255.255.255.255, 4294967295"
    })
    void parse_roundTripsKnownAddresses(String dotted, long unsigned) {
        Ipv4Address address = Ipv4Address.parse(dotted);
        assertEquals(dotted, address.toString());
        assertEquals(unsigned, address.toUnsignedLong());
        assertEquals(address, Ipv4Address.ofUnsignedLong(unsigned));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "10.0.0",
            "10.0.0.0.1",
            "10.0.0.256",
            "10.0.-1.0",
            "10.0.0.01",
            "10.0.0.a",
            "10..0.1",
            "  ",
            "10.0.0."
    })
    void parse_rejectsInvalid(String input) {
        assertThrows(InvalidCidrException.class, () -> Ipv4Address.parse(input));
    }

    @Test
    void compare_usesUnsignedOrdering() {
        Ipv4Address low = Ipv4Address.parse("1.0.0.0");
        Ipv4Address high = Ipv4Address.parse("255.0.0.0");
        assertTrue(low.isLessThan(high));
        assertTrue(high.isGreaterThan(low));
        // Signed int would reverse these; unsigned must not.
        assertTrue(Ipv4Address.parse("128.0.0.0").isGreaterThan(Ipv4Address.parse("127.0.0.0")));
    }

    @Test
    void plus_and_minus_detectOverflow() {
        Ipv4Address max = Ipv4Address.parse("255.255.255.255");
        assertThrows(ArithmeticException.class, () -> max.plus(1));
        assertEquals(Ipv4Address.parse("255.255.255.254"), max.minus(1));

        Ipv4Address zero = Ipv4Address.parse("0.0.0.0");
        assertThrows(ArithmeticException.class, () -> zero.minus(1));
        assertEquals(Ipv4Address.parse("0.0.0.1"), zero.plus(1));
    }

    @Test
    void ofUnsignedLong_rejectsOutOfRange() {
        assertThrows(InvalidCidrException.class, () -> Ipv4Address.ofUnsignedLong(-1));
        assertThrows(InvalidCidrException.class, () -> Ipv4Address.ofUnsignedLong(1L << 32));
    }
}
