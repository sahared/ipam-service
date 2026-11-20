package com.sahared.ipam.allocation;

import com.sahared.ipam.cidr.FirstFitGapWalker;
import java.math.BigInteger;

/**
 * Free half-open range. {@code addressCount} is a {@link BigInteger} so IPv6
 * gaps larger than {@code 2^63} serialize correctly.
 */
public record FreeBlockResponse(String start, String endExclusive, BigInteger addressCount) {

    public static FreeBlockResponse from(FirstFitGapWalker.FreeRange range) {
        String end = range.endExclusive()
                .map(Object::toString)
                .orElse("256.0.0.0"); // sentinel past IPv4 space for a full /0 pool
        return new FreeBlockResponse(
                range.start().toString(), end, BigInteger.valueOf(range.addressCount()));
    }

    public static FreeBlockResponse from(FirstFitGapWalker.Ipv6FreeRange range) {
        // When the free range ends at 2^128 (full /0 pool), there is no valid
        // IPv6 address for endExclusive — use a documentation sentinel.
        String end = range.endExclusive()
                .map(Object::toString)
                .orElse("10000::");
        return new FreeBlockResponse(range.start().toString(), end, range.addressCount());
    }
}
