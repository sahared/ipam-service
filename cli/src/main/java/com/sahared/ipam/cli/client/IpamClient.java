package com.sahared.ipam.cli.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Thin HTTP client for the IPAM REST API. No allocation logic — only transport.
 */
public final class IpamClient {

    public static final String API_KEY_HEADER = "X-API-Key";
    public static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";

    private final HttpClient http;
    private final String baseUrl;
    private final String apiKey;
    private final ObjectMapper mapper;

    public IpamClient(HttpClient http, String baseUrl, String apiKey) {
        this.http = Objects.requireNonNull(http, "http");
        this.baseUrl = Objects.requireNonNull(baseUrl, "baseUrl");
        this.apiKey = apiKey == null ? "" : apiKey;
        this.mapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    }

    public ObjectMapper mapper() {
        return mapper;
    }

    public JsonNode createPool(String name, String cidr, UUID parentId, Integer cooldownSeconds)
            throws IOException, InterruptedException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("cidr", cidr);
        if (parentId != null) {
            body.put("parentId", parentId.toString());
        }
        if (cooldownSeconds != null) {
            body.put("cooldownSeconds", cooldownSeconds);
        }
        return sendJson("POST", "/v1/pools", body, null, true);
    }

    public JsonNode getPool(UUID poolId) throws IOException, InterruptedException {
        return send("GET", "/v1/pools/" + poolId, null, null, false);
    }

    public JsonNode allocate(
            UUID poolId,
            String cidr,
            Integer prefixLength,
            String owner,
            String reason,
            String ticket,
            String idempotencyKey)
            throws IOException, InterruptedException {
        Map<String, Object> body = new LinkedHashMap<>();
        if (cidr != null) {
            body.put("cidr", cidr);
        }
        if (prefixLength != null) {
            body.put("prefixLength", prefixLength);
        }
        body.put("owner", owner);
        if (reason != null) {
            body.put("reason", reason);
        }
        if (ticket != null) {
            body.put("ticket", ticket);
        }
        return sendJson("POST", "/v1/pools/" + poolId + "/allocations", body, idempotencyKey, true);
    }

    public JsonNode release(UUID allocationId) throws IOException, InterruptedException {
        return send("DELETE", "/v1/allocations/" + allocationId, null, null, true);
    }

    public JsonNode lookupByIp(String ip) throws IOException, InterruptedException {
        String encoded = URLEncoder.encode(ip, StandardCharsets.UTF_8);
        return send("GET", "/v1/allocations?ip=" + encoded, null, null, false);
    }

    public JsonNode freeBlocks(UUID poolId) throws IOException, InterruptedException {
        return send("GET", "/v1/pools/" + poolId + "/free-blocks", null, null, false);
    }

    public JsonNode auditByPool(UUID poolId, int limit) throws IOException, InterruptedException {
        return send("GET", "/v1/pools/" + poolId + "/audit?limit=" + limit, null, null, false);
    }

    public JsonNode auditByAllocation(UUID allocationId, int limit)
            throws IOException, InterruptedException {
        return send(
                "GET",
                "/v1/allocations/" + allocationId + "/audit?limit=" + limit,
                null,
                null,
                false);
    }

    private JsonNode sendJson(
            String method, String path, Object body, String idempotencyKey, boolean auth)
            throws IOException, InterruptedException {
        byte[] bytes = mapper.writeValueAsBytes(body);
        return send(method, path, bytes, idempotencyKey, auth);
    }

    private JsonNode send(
            String method, String path, byte[] body, String idempotencyKey, boolean auth)
            throws IOException, InterruptedException {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + path))
                .timeout(Duration.ofSeconds(30))
                .header("Accept", "application/json");

        if (auth) {
            builder.header(API_KEY_HEADER, apiKey);
        }
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            builder.header(IDEMPOTENCY_KEY_HEADER, idempotencyKey);
        }

        if (body != null) {
            builder.header("Content-Type", "application/json");
            builder.method(method, HttpRequest.BodyPublishers.ofByteArray(body));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }

        HttpResponse<String> response =
                http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        int status = response.statusCode();
        String responseBody = response.body() == null ? "" : response.body();

        if (status < 200 || status >= 300) {
            String title = extractTitle(responseBody).orElse("request failed");
            throw new IpamHttpException(status, title, responseBody);
        }
        if (responseBody.isBlank()) {
            return mapper.createObjectNode();
        }
        return mapper.readTree(responseBody);
    }

    private java.util.Optional<String> extractTitle(String body) {
        if (body == null || body.isBlank()) {
            return java.util.Optional.empty();
        }
        try {
            JsonNode node = mapper.readTree(body);
            if (node.hasNonNull("title")) {
                String title = node.get("title").asText();
                if (node.hasNonNull("detail")) {
                    return java.util.Optional.of(title + " — " + node.get("detail").asText());
                }
                return java.util.Optional.of(title);
            }
        } catch (IOException ignored) {
            // fall through
        }
        return java.util.Optional.empty();
    }
}
