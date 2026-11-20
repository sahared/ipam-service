package com.sahared.ipam.cli.client;

/** Thrown when the IPAM REST API returns a non-2xx status. */
public final class IpamHttpException extends RuntimeException {

    private final int statusCode;
    private final String body;

    public IpamHttpException(int statusCode, String message, String body) {
        super(message);
        this.statusCode = statusCode;
        this.body = body;
    }

    public int statusCode() {
        return statusCode;
    }

    public String body() {
        return body;
    }

    public String message() {
        return getMessage();
    }
}
