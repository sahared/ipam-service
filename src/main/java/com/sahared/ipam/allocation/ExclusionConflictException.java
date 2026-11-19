package com.sahared.ipam.allocation;

/**
 * Signals a GiST exclusion / deadlock on a specific candidate CIDR so optimistic
 * allocate can skip that candidate and retry in a <em>new</em> transaction.
 */
final class ExclusionConflictException extends RuntimeException {

    private final String cidr;

    ExclusionConflictException(String cidr, Throwable cause) {
        super("allocation conflict on " + cidr, cause);
        this.cidr = cidr;
    }

    String cidr() {
        return cidr;
    }
}
