package com.sahared.ipam.cli.cmd;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.UUID;
import java.util.concurrent.Callable;
import picocli.CommandLine.ArgGroup;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

@Command(
        name = "allocate",
        description = "Allocate a CIDR from a pool by size or exact CIDR.")
public class AllocateCommand extends CliSupport implements Callable<Integer> {

    @Option(names = "--pool", required = true, description = "Pool UUID")
    UUID poolId;

    @Option(names = "--owner", required = true, description = "Allocation owner")
    String owner;

    @Option(names = "--reason", description = "Reason for the allocation")
    String reason;

    @Option(names = "--ticket", description = "Ticket / change reference")
    String ticket;

    @Option(
            names = {"--idempotency-key", "-k"},
            description = "Idempotency-Key header value")
    String idempotencyKey;

    @ArgGroup(exclusive = true, multiplicity = "1")
    SizeOrCidr sizeOrCidr;

    static class SizeOrCidr {
        @Option(
                names = "--prefix-length",
                description = "Allocate by size (first-fit / buddy per server config)")
        Integer prefixLength;

        @Option(names = "--cidr", description = "Allocate an exact CIDR")
        String cidr;
    }

    @Override
    public Integer call() throws Exception {
        JsonNode result = client()
                .allocate(
                        poolId,
                        sizeOrCidr.cidr,
                        sizeOrCidr.prefixLength,
                        owner,
                        reason,
                        ticket,
                        idempotencyKey);
        out().write(result);
        return 0;
    }
}
