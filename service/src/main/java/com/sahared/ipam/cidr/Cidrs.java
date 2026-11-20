package com.sahared.ipam.cidr;

import java.util.Objects;

/**
 * Family-detecting parse helpers for mixed IPv4/IPv6 surfaces. Keeps
 * {@link Ipv4Cidr} / {@link Ipv6Cidr} APIs intact while services dispatch on
 * {@link IpFamily}.
 */
public final class Cidrs {

    private Cidrs() {
    }

    /** Detects family from a CIDR string without fully validating host bits. */
    public static IpFamily familyOfCidr(String cidr) {
        Objects.requireNonNull(cidr, "cidr");
        String trimmed = cidr.trim();
        int slash = trimmed.lastIndexOf('/');
        String addressPart = slash < 0 ? trimmed : trimmed.substring(0, slash);
        return familyOfAddress(addressPart);
    }

    public static IpFamily familyOfAddress(String address) {
        Objects.requireNonNull(address, "address");
        String trimmed = address.trim();
        if (trimmed.indexOf(':') >= 0) {
            return IpFamily.IPV6;
        }
        if (trimmed.indexOf('.') >= 0) {
            return IpFamily.IPV4;
        }
        throw new InvalidCidrException("Cannot determine address family: " + address);
    }

    /** Parses and validates a CIDR as either IPv4 or IPv6; returns family. */
    public static ParsedCidr parse(String cidr) {
        IpFamily family = familyOfCidr(cidr);
        return switch (family) {
            case IPV4 -> {
                Ipv4Cidr v4 = Ipv4Cidr.parse(cidr);
                yield new ParsedCidr(family, v4.toString(), null, v4);
            }
            case IPV6 -> {
                Ipv6Cidr v6 = Ipv6Cidr.parse(cidr);
                yield new ParsedCidr(family, v6.toString(), v6, null);
            }
        };
    }

    /** Validates a host address of either family; returns normalized text. */
    public static String normalizeAddress(String address) {
        return switch (familyOfAddress(address)) {
            case IPV4 -> Ipv4Address.parse(address).toString();
            case IPV6 -> Ipv6Address.parse(address).toString();
        };
    }

    /**
     * Parsed CIDR holding exactly one of the family-specific values.
     */
    public record ParsedCidr(IpFamily family, String normalized, Ipv6Cidr ipv6, Ipv4Cidr ipv4) {
        public ParsedCidr {
            Objects.requireNonNull(family, "family");
            Objects.requireNonNull(normalized, "normalized");
            if (family == IpFamily.IPV4 && ipv4 == null) {
                throw new IllegalArgumentException("ipv4 required");
            }
            if (family == IpFamily.IPV6 && ipv6 == null) {
                throw new IllegalArgumentException("ipv6 required");
            }
        }

        public int prefixLength() {
            return family == IpFamily.IPV4 ? ipv4.prefixLength() : ipv6.prefixLength();
        }

        public boolean contains(ParsedCidr other) {
            Objects.requireNonNull(other, "other");
            if (family != other.family) {
                return false;
            }
            return family == IpFamily.IPV4
                    ? ipv4.contains(other.ipv4)
                    : ipv6.contains(other.ipv6);
        }
    }
}
