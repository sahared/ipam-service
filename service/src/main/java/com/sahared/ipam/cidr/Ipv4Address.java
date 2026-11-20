package com.sahared.ipam.cidr;

import java.util.Objects;

/**
 * An IPv4 host address, stored as an unsigned 32-bit value in a signed {@code int}.
 * Comparisons and arithmetic use unsigned semantics.
 */
public final class Ipv4Address implements Comparable<Ipv4Address> {

    private final int value;

    private Ipv4Address(int value) {
        this.value = value;
    }

    /** Creates an address from its unsigned 32-bit representation. */
    public static Ipv4Address ofUint(int unsignedValue) {
        return new Ipv4Address(unsignedValue);
    }

    /** Creates an address from an unsigned long in {@code [0, 2^32)}. */
    public static Ipv4Address ofUnsignedLong(long unsignedValue) {
        if (unsignedValue < 0L || unsignedValue > 0xFFFF_FFFFL) {
            throw new InvalidCidrException(
                    "IPv4 address out of range: " + unsignedValue);
        }
        return new Ipv4Address((int) unsignedValue);
    }

    /**
     * Parses a dotted-quad string such as {@code 10.0.0.1}.
     *
     * @throws InvalidCidrException if the string is not a valid IPv4 address
     */
    public static Ipv4Address parse(String dottedQuad) {
        Objects.requireNonNull(dottedQuad, "dottedQuad");
        String trimmed = dottedQuad.trim();
        String[] parts = trimmed.split("\\.", -1);
        if (parts.length != 4) {
            throw new InvalidCidrException(
                    "Expected four octets in IPv4 address: " + dottedQuad);
        }
        int value = 0;
        for (String part : parts) {
            int octet = parseOctet(part, dottedQuad);
            value = (value << 8) | octet;
        }
        return new Ipv4Address(value);
    }

    private static int parseOctet(String part, String original) {
        if (part.isEmpty() || part.length() > 3) {
            throw new InvalidCidrException("Invalid IPv4 octet in: " + original);
        }
        // Reject leading zeros except for a lone "0" (keeps parsing strict and unambiguous).
        if (part.length() > 1 && part.charAt(0) == '0') {
            throw new InvalidCidrException("Leading zeros not allowed in: " + original);
        }
        int octet;
        try {
            octet = Integer.parseInt(part);
        } catch (NumberFormatException e) {
            throw new InvalidCidrException("Invalid IPv4 octet in: " + original, e);
        }
        if (octet < 0 || octet > 255) {
            throw new InvalidCidrException("IPv4 octet out of range in: " + original);
        }
        return octet;
    }

    /** Unsigned 32-bit value of this address. */
    public int toUint() {
        return value;
    }

    /** Unsigned long in {@code [0, 2^32)}. */
    public long toUnsignedLong() {
        return Integer.toUnsignedLong(value);
    }

    @Override
    public int compareTo(Ipv4Address other) {
        return Integer.compareUnsigned(this.value, other.value);
    }

    public boolean isLessThan(Ipv4Address other) {
        return compareTo(other) < 0;
    }

    public boolean isLessThanOrEqual(Ipv4Address other) {
        return compareTo(other) <= 0;
    }

    public boolean isGreaterThan(Ipv4Address other) {
        return compareTo(other) > 0;
    }

    public boolean isGreaterThanOrEqual(Ipv4Address other) {
        return compareTo(other) >= 0;
    }

    /**
     * Returns {@code this + delta} with unsigned wrap detection.
     *
     * @throws ArithmeticException if the result would wrap past {@code 255.255.255.255}
     */
    public Ipv4Address plus(long delta) {
        if (delta < 0L) {
            throw new IllegalArgumentException("delta must be non-negative: " + delta);
        }
        long sum = toUnsignedLong() + delta;
        if (sum > 0xFFFF_FFFFL) {
            throw new ArithmeticException(
                    "IPv4 address overflow: " + this + " + " + delta);
        }
        return ofUnsignedLong(sum);
    }

    /**
     * Returns {@code this - delta} with unsigned underflow detection.
     *
     * @throws ArithmeticException if the result would go below {@code 0.0.0.0}
     */
    public Ipv4Address minus(long delta) {
        if (delta < 0L) {
            throw new IllegalArgumentException("delta must be non-negative: " + delta);
        }
        long diff = toUnsignedLong() - delta;
        if (diff < 0L) {
            throw new ArithmeticException(
                    "IPv4 address underflow: " + this + " - " + delta);
        }
        return ofUnsignedLong(diff);
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof Ipv4Address other)) {
            return false;
        }
        return value == other.value;
    }

    @Override
    public int hashCode() {
        return Integer.hashCode(value);
    }

    @Override
    public String toString() {
        return ((value >>> 24) & 0xFF)
                + "."
                + ((value >>> 16) & 0xFF)
                + "."
                + ((value >>> 8) & 0xFF)
                + "."
                + (value & 0xFF);
    }
}
