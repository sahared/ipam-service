package com.sahared.ipam.cidr;

/** IP address family for a CIDR or host address. */
public enum IpFamily {
    IPV4(32),
    IPV6(128);

    private final int maxPrefixLength;

    IpFamily(int maxPrefixLength) {
        this.maxPrefixLength = maxPrefixLength;
    }

    public int maxPrefixLength() {
        return maxPrefixLength;
    }
}
