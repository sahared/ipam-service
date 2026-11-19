package com.sahared.ipam.cidr;

/**
 * Thrown when a CIDR string or address/prefix combination is invalid
 * (bad octets, illegal prefix length, or host bits set in the network address).
 */
public final class InvalidCidrException extends IllegalArgumentException {

    public InvalidCidrException(String message) {
        super(message);
    }

    public InvalidCidrException(String message, Throwable cause) {
        super(message, cause);
    }
}
