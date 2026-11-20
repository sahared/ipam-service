package com.sahared.ipam.cli;

import com.sahared.ipam.cli.client.IpamClient;
import com.sahared.ipam.cli.cmd.AllocateCommand;
import com.sahared.ipam.cli.cmd.AuditCommand;
import com.sahared.ipam.cli.cmd.FreeBlocksCommand;
import com.sahared.ipam.cli.cmd.LookupCommand;
import com.sahared.ipam.cli.cmd.PoolCommand;
import com.sahared.ipam.cli.cmd.ReleaseCommand;
import com.sahared.ipam.cli.output.OutputFormat;
import com.sahared.ipam.cli.output.OutputWriter;
import java.net.http.HttpClient;
import java.time.Duration;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.ScopeType;

/**
 * Picocli entry point for the IPAM REST CLI. Talks to a running service — does not
 * reimplement allocation logic.
 */
@Command(
        name = "ipam",
        mixinStandardHelpOptions = true,
        version = "ipam-cli 0.1.0",
        description = "CLI client for the Fabric IPAM REST service.",
        subcommands = {
            PoolCommand.class,
            AllocateCommand.class,
            ReleaseCommand.class,
            LookupCommand.class,
            FreeBlocksCommand.class,
            AuditCommand.class
        })
public class IpamCli implements Runnable {

    @Option(
            names = {"--base-url"},
            description = "IPAM service base URL (env: IPAM_BASE_URL). Default: ${DEFAULT-VALUE}",
            defaultValue = "${env:IPAM_BASE_URL:-http://localhost:8080}",
            scope = ScopeType.INHERIT)
    String baseUrl;

    @Option(
            names = {"--api-key"},
            description = "API key for mutating calls (env: IPAM_API_KEY). Default: ${DEFAULT-VALUE}",
            defaultValue = "${env:IPAM_API_KEY:-dev-api-key-change-me}",
            scope = ScopeType.INHERIT)
    String apiKey;

    @Option(
            names = {"--format", "-f"},
            description = "Output format: ${COMPLETION-CANDIDATES}. Default: ${DEFAULT-VALUE}",
            defaultValue = "text",
            scope = ScopeType.INHERIT)
    OutputFormat format;

    private IpamClient client;
    private OutputWriter out;

    public IpamClient client() {
        if (client == null) {
            HttpClient http = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(10))
                    .build();
            client = new IpamClient(http, trimTrailingSlash(baseUrl), apiKey);
        }
        return client;
    }

    public OutputWriter out() {
        if (out == null) {
            out = new OutputWriter(format);
        }
        return out;
    }

    /** Visible for tests. */
    void inject(IpamClient client, OutputWriter out) {
        this.client = client;
        this.out = out;
    }

    @Override
    public void run() {
        CommandLine.usage(this, System.out);
    }

    public static void main(String[] args) {
        int code = new CommandLine(new IpamCli())
                .setExecutionExceptionHandler(new CliExceptionHandler())
                .execute(args);
        System.exit(code);
    }

    static String trimTrailingSlash(String url) {
        if (url == null || url.isBlank()) {
            return "http://localhost:8080";
        }
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
