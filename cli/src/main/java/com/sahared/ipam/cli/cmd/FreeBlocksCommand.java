package com.sahared.ipam.cli.cmd;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.UUID;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

@Command(name = "free-blocks", description = "List free half-open ranges in a pool.")
public class FreeBlocksCommand extends CliSupport implements Callable<Integer> {

    @Parameters(index = "0", description = "Pool UUID")
    UUID poolId;

    @Override
    public Integer call() throws Exception {
        JsonNode result = client().freeBlocks(poolId);
        out().write(result);
        return 0;
    }
}
