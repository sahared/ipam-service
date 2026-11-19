package com.sahared.ipam.allocation;

import com.sahared.ipam.cidr.FirstFitGapWalker;

public record FreeBlockResponse(String start, String endExclusive, long addressCount) {

    public static FreeBlockResponse from(FirstFitGapWalker.FreeRange range) {
        String end = range.endExclusive()
                .map(Object::toString)
                .orElse("256.0.0.0"); // sentinel past IPv4 space for a full /0 pool
        return new FreeBlockResponse(range.start().toString(), end, range.addressCount());
    }
}
