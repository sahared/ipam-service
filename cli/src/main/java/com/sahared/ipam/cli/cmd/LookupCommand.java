package com.sahared.ipam.cli.cmd;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

@Command(name = "lookup", description = "Find the active allocation covering an IP.")
public class LookupCommand extends CliSupport implements Callable<Integer> {

    @Option(names = "--ip", required = true, description = "IPv4 or IPv6 address")
    String ip;

    @Override
    public Integer call() throws Exception {
        JsonNode result = client().lookupByIp(ip);
        out().write(result);
        return 0;
    }
}
