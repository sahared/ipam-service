package com.sahared.ipam.cli.cmd;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.UUID;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

@Command(
        name = "audit",
        description = "List audit events for a pool or allocation.",
        subcommands = {AuditCommand.Pool.class, AuditCommand.Allocation.class})
public class AuditCommand implements Runnable {

    @Override
    public void run() {
        picocli.CommandLine.usage(this, System.out);
    }

    @Command(name = "pool", description = "Audit events for a pool.")
    static class Pool extends CliSupport implements Callable<Integer> {

        @Parameters(index = "0", description = "Pool UUID")
        UUID poolId;

        @Option(names = "--limit", defaultValue = "50", description = "Max events (default: 50)")
        int limit;

        @Override
        public Integer call() throws Exception {
            JsonNode result = client().auditByPool(poolId, limit);
            out().write(result);
            return 0;
        }
    }

    @Command(name = "allocation", description = "Audit events for an allocation.")
    static class Allocation extends CliSupport implements Callable<Integer> {

        @Parameters(index = "0", description = "Allocation UUID")
        UUID allocationId;

        @Option(names = "--limit", defaultValue = "50", description = "Max events (default: 50)")
        int limit;

        @Override
        public Integer call() throws Exception {
            JsonNode result = client().auditByAllocation(allocationId, limit);
            out().write(result);
            return 0;
        }
    }
}
