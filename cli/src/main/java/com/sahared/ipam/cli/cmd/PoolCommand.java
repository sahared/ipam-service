package com.sahared.ipam.cli.cmd;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.UUID;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

@Command(
        name = "pool",
        description = "Create or get an IPAM pool.",
        subcommands = {PoolCommand.Create.class, PoolCommand.Get.class})
public class PoolCommand implements Runnable {

    @Override
    public void run() {
        picocli.CommandLine.usage(this, System.out);
    }

    @Command(name = "create", description = "Create a root or child pool.")
    static class Create extends CliSupport implements Callable<Integer> {

        @Option(names = "--name", required = true, description = "Pool name")
        String name;

        @Option(names = "--cidr", required = true, description = "Pool CIDR (IPv4 or IPv6)")
        String cidr;

        @Option(names = "--parent-id", description = "Parent pool UUID (optional)")
        UUID parentId;

        @Option(names = "--cooldown-seconds", description = "Release cooldown in seconds")
        Integer cooldownSeconds;

        @Override
        public Integer call() throws Exception {
            JsonNode result = client().createPool(name, cidr, parentId, cooldownSeconds);
            out().write(result);
            return 0;
        }
    }

    @Command(name = "get", description = "Get a pool by id (includes utilization).")
    static class Get extends CliSupport implements Callable<Integer> {

        @Parameters(index = "0", description = "Pool UUID")
        UUID poolId;

        @Override
        public Integer call() throws Exception {
            JsonNode result = client().getPool(poolId);
            out().write(result);
            return 0;
        }
    }
}
