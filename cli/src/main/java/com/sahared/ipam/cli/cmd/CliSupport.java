package com.sahared.ipam.cli.cmd;

import com.sahared.ipam.cli.IpamCli;
import com.sahared.ipam.cli.client.IpamClient;
import com.sahared.ipam.cli.output.OutputWriter;
import picocli.CommandLine;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Spec;

/** Shared access to the root CLI's client and output writer (works for nested commands). */
abstract class CliSupport {

    @Spec
    CommandSpec spec;

    protected IpamCli root() {
        CommandLine line = spec.commandLine();
        while (line.getParent() != null) {
            line = line.getParent();
        }
        return line.getCommand();
    }

    protected IpamClient client() {
        return root().client();
    }

    protected OutputWriter out() {
        return root().out();
    }
}
