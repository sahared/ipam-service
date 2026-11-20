package com.sahared.ipam.cli.cmd;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.UUID;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

@Command(name = "release", description = "Release an allocation by id.")
public class ReleaseCommand extends CliSupport implements Callable<Integer> {

    @Parameters(index = "0", description = "Allocation UUID")
    UUID allocationId;

    @Override
    public Integer call() throws Exception {
        JsonNode result = client().release(allocationId);
        out().write(result);
        return 0;
    }
}
