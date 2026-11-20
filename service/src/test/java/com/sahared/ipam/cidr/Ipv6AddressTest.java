package com.sahared.ipam.cidr;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class Ipv6AddressTest {

    @ParameterizedTest
    @CsvSource({
            "::, 0",
            "::1, 1",
            "2001:db8::, 42540766411282592856903984951653826560",
            "ffff:ffff:ffff:ffff:ffff:ffff:ffff:ffff, 340282366920938463463374607431768211455"
    })
    void parse_roundTripsCanonicalForm(String text, String decimal) {
        Ipv6Address addr = Ipv6Address.parse(text);
        assertEquals(new BigInteger(decimal), addr.toBigInteger());
        assertEquals(Ipv6Address.parse(text).toString(), addr.toString());
        // Re-parse canonical form
        assertEquals(addr, Ipv6Address.parse(addr.toString()));
    }

    @Test
    void toString_compressesLongestZeroRun() {
        assertEquals("2001:db8::1", Ipv6Address.parse("2001:db8:0:0:0:0:0:1").toString());
        assertEquals("::", Ipv6Address.parse("0:0:0:0:0:0:0:0").toString());
        assertEquals("::1", Ipv6Address.parse("0:0:0:0:0:0:0:1").toString());
        assertEquals("2001:db8::", Ipv6Address.parse("2001:db8:0:0:0:0:0:0").toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "10.0.0.1",
            "gggg::",
            "2001:db8::1%eth0",
            "::ffff:10.0.0.1",
            "not-an-ip"
    })
    void parse_rejectsInvalid(String text) {
        assertThrows(InvalidCidrException.class, () -> Ipv6Address.parse(text));
    }

    @Test
    void plusAndMinus() {
        Ipv6Address a = Ipv6Address.parse("2001:db8::");
        assertEquals(
                Ipv6Address.parse("2001:db8::1"),
                a.plus(BigInteger.ONE));
        assertEquals(
                a,
                Ipv6Address.parse("2001:db8::1").minus(BigInteger.ONE));
        assertThrows(
                ArithmeticException.class,
                () -> Ipv6Address.parse("::").minus(BigInteger.ONE));
        assertThrows(
                ArithmeticException.class,
                () -> Ipv6Address.parse("ffff:ffff:ffff:ffff:ffff:ffff:ffff:ffff")
                        .plus(BigInteger.ONE));
    }

    @Test
    void compareUnsigned() {
        assertTrue(Ipv6Address.parse("::").isLessThan(Ipv6Address.parse("::1")));
        assertTrue(Ipv6Address.parse("2001:db8::1")
                .isGreaterThan(Ipv6Address.parse("2001:db8::")));
    }
}
