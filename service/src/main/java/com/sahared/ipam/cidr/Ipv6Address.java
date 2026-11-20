package com.sahared.ipam.cidr;

import java.math.BigInteger;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.Objects;

/**
 * An IPv6 host address, stored as an unsigned 128-bit {@link BigInteger}.
 * Comparisons and arithmetic use unsigned semantics. Formatting follows RFC 5952
 * (lowercase hex, longest {@code ::} run of two or more hextets, leftmost on ties).
 */
public final class Ipv6Address implements Comparable<Ipv6Address> {

    static final BigInteger MAX_VALUE =
            BigInteger.ONE.shiftLeft(128).subtract(BigInteger.ONE);

    private final BigInteger value;

    private Ipv6Address(BigInteger value) {
        this.value = value;
    }

    /** Creates an address from its unsigned 128-bit representation. */
    public static Ipv6Address ofBigInteger(BigInteger unsignedValue) {
        Objects.requireNonNull(unsignedValue, "unsignedValue");
        if (unsignedValue.signum() < 0 || unsignedValue.compareTo(MAX_VALUE) > 0) {
            throw new InvalidCidrException("IPv6 address out of range: " + unsignedValue);
        }
        return new Ipv6Address(unsignedValue);
    }

    /**
     * Parses an IPv6 textual address (compressed or full form).
     *
     * @throws InvalidCidrException if the string is not a valid IPv6 address
     */
    public static Ipv6Address parse(String text) {
        Objects.requireNonNull(text, "text");
        String trimmed = text.trim();
        if (trimmed.isEmpty() || trimmed.indexOf(':') < 0) {
            throw new InvalidCidrException("Expected IPv6 address: " + text);
        }
        if (trimmed.indexOf('%') >= 0) {
            throw new InvalidCidrException("IPv6 zone identifiers are not supported: " + text);
        }
        if (trimmed.indexOf('.') >= 0) {
            throw new InvalidCidrException(
                    "IPv4-embedded IPv6 forms are not supported: " + text);
        }
        try {
            InetAddress addr = InetAddress.getByName(trimmed);
            if (!(addr instanceof Inet6Address inet6)) {
                throw new InvalidCidrException("Expected IPv6 address: " + text);
            }
            return ofBigInteger(new BigInteger(1, inet6.getAddress()));
        } catch (UnknownHostException e) {
            throw new InvalidCidrException("Invalid IPv6 address: " + text, e);
        } catch (IllegalArgumentException e) {
            throw new InvalidCidrException("Invalid IPv6 address: " + text, e);
        }
    }

    /** Unsigned 128-bit value of this address. */
    public BigInteger toBigInteger() {
        return value;
    }

    @Override
    public int compareTo(Ipv6Address other) {
        return value.compareTo(other.value);
    }

    public boolean isLessThan(Ipv6Address other) {
        return compareTo(other) < 0;
    }

    public boolean isLessThanOrEqual(Ipv6Address other) {
        return compareTo(other) <= 0;
    }

    public boolean isGreaterThan(Ipv6Address other) {
        return compareTo(other) > 0;
    }

    public boolean isGreaterThanOrEqual(Ipv6Address other) {
        return compareTo(other) >= 0;
    }

    /**
     * Returns {@code this + delta} with unsigned overflow detection.
     *
     * @throws ArithmeticException if the result would wrap past {@code ffff:…:ffff}
     */
    public Ipv6Address plus(BigInteger delta) {
        Objects.requireNonNull(delta, "delta");
        if (delta.signum() < 0) {
            throw new IllegalArgumentException("delta must be non-negative: " + delta);
        }
        BigInteger sum = value.add(delta);
        if (sum.compareTo(MAX_VALUE) > 0) {
            throw new ArithmeticException("IPv6 address overflow: " + this + " + " + delta);
        }
        return ofBigInteger(sum);
    }

    /**
     * Returns {@code this - delta} with unsigned underflow detection.
     *
     * @throws ArithmeticException if the result would go below {@code ::}
     */
    public Ipv6Address minus(BigInteger delta) {
        Objects.requireNonNull(delta, "delta");
        if (delta.signum() < 0) {
            throw new IllegalArgumentException("delta must be non-negative: " + delta);
        }
        BigInteger diff = value.subtract(delta);
        if (diff.signum() < 0) {
            throw new ArithmeticException("IPv6 address underflow: " + this + " - " + delta);
        }
        return ofBigInteger(diff);
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof Ipv6Address other)) {
            return false;
        }
        return value.equals(other.value);
    }

    @Override
    public int hashCode() {
        return value.hashCode();
    }

    /** RFC 5952 canonical textual form. */
    @Override
    public String toString() {
        int[] hextets = toHextets();
        int bestStart = -1;
        int bestLen = 0;
        int runStart = -1;
        for (int i = 0; i <= 8; i++) {
            if (i < 8 && hextets[i] == 0) {
                if (runStart < 0) {
                    runStart = i;
                }
            } else if (runStart >= 0) {
                int runLen = i - runStart;
                if (runLen > bestLen) {
                    bestStart = runStart;
                    bestLen = runLen;
                }
                runStart = -1;
            }
        }
        if (bestLen < 2) {
            bestStart = -1;
            bestLen = 0;
        }

        StringBuilder sb = new StringBuilder(39);
        boolean justCompressed = false;
        for (int i = 0; i < 8; i++) {
            if (bestLen >= 2 && i == bestStart) {
                sb.append("::");
                justCompressed = true;
                i += bestLen - 1;
                continue;
            }
            if (!sb.isEmpty() && !justCompressed) {
                sb.append(':');
            }
            justCompressed = false;
            sb.append(Integer.toHexString(hextets[i]));
        }
        return sb.toString().toLowerCase(Locale.ROOT);
    }

    private int[] toHextets() {
        byte[] bytes = toBytes();
        int[] hextets = new int[8];
        for (int i = 0; i < 8; i++) {
            hextets[i] = ((bytes[i * 2] & 0xFF) << 8) | (bytes[i * 2 + 1] & 0xFF);
        }
        return hextets;
    }

    private byte[] toBytes() {
        byte[] raw = value.toByteArray();
        byte[] bytes = new byte[16];
        if (raw.length >= 16) {
            System.arraycopy(raw, raw.length - 16, bytes, 0, 16);
        } else {
            System.arraycopy(raw, 0, bytes, 16 - raw.length, raw.length);
        }
        return bytes;
    }
}
