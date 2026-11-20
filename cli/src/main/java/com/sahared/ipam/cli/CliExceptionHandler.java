package com.sahared.ipam.cli;

import com.sahared.ipam.cli.client.IpamHttpException;
import picocli.CommandLine;
import picocli.CommandLine.IExecutionExceptionHandler;
import picocli.CommandLine.ParseResult;

/**
 * Maps HTTP failures to nonzero exit codes and prints a clear error message.
 */
public final class CliExceptionHandler implements IExecutionExceptionHandler {

    @Override
    public int handleExecutionException(Exception ex, CommandLine cmd, ParseResult parseResult) {
        Throwable cause = unwrap(ex);
        if (cause instanceof IpamHttpException http) {
            System.err.println("HTTP " + http.statusCode() + ": " + http.message());
            if (http.body() != null && !http.body().isBlank()) {
                System.err.println(http.body());
            }
            // Process exit codes are 0–255; surface the HTTP status on stderr instead.
            return 1;
        }
        System.err.println("Error: " + cause.getMessage());
        return 1;
    }

    private static Throwable unwrap(Throwable t) {
        Throwable cur = t;
        while (cur.getCause() != null && cur.getCause() != cur) {
            if (cur instanceof IpamHttpException) {
                return cur;
            }
            cur = cur.getCause();
        }
        return cur;
    }
}
