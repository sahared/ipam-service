package com.sahared.ipam.cli;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.delete;
import static com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

class IpamCliWireMockTest {

    private WireMockServer server;
    private PrintStream originalOut;
    private PrintStream originalErr;
    private ByteArrayOutputStream capturedOut;
    private ByteArrayOutputStream capturedErr;

    @BeforeEach
    void setUp() {
        server = new WireMockServer(WireMockConfiguration.wireMockConfig().dynamicPort());
        server.start();

        originalOut = System.out;
        originalErr = System.err;
        capturedOut = new ByteArrayOutputStream();
        capturedErr = new ByteArrayOutputStream();
        System.setOut(new PrintStream(capturedOut, true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(capturedErr, true, StandardCharsets.UTF_8));
    }

    @AfterEach
    void tearDown() {
        System.setOut(originalOut);
        System.setErr(originalErr);
        if (server != null) {
            server.stop();
        }
    }

    @Test
    void createPoolSendsApiKeyAndBody() {
        server.stubFor(post(urlEqualTo("/v1/pools"))
                .willReturn(aResponse()
                        .withStatus(201)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""
                                {"id":"11111111-1111-1111-1111-111111111111",
                                 "name":"fabric-root","cidr":"10.0.0.0/8",
                                 "parentId":null,"cooldownSeconds":0,"version":0}
                                """)));

        int code = run("pool", "create", "--name", "fabric-root", "--cidr", "10.0.0.0/8",
                "--format", "json");

        assertEquals(0, code);
        server.verify(postRequestedFor(urlEqualTo("/v1/pools"))
                .withHeader("X-API-Key", equalTo("test-key"))
                .withRequestBody(equalToJson("""
                        {"name":"fabric-root","cidr":"10.0.0.0/8"}
                        """)));
        assertTrue(stdout().contains("fabric-root"));
    }

    @Test
    void allocateBySizeSendsIdempotencyKey() {
        String poolId = "22222222-2222-2222-2222-222222222222";
        server.stubFor(post(urlEqualTo("/v1/pools/" + poolId + "/allocations"))
                .willReturn(aResponse()
                        .withStatus(201)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""
                                {"id":"33333333-3333-3333-3333-333333333333",
                                 "poolId":"%s","cidr":"10.0.0.0/26",
                                 "owner":"team-net","status":"ACTIVE"}
                                """.formatted(poolId))));

        int code = run("allocate", "--pool", poolId, "--prefix-length", "26",
                "--owner", "team-net", "--reason", "leaf",
                "--idempotency-key", "leaf-1", "--format", "json");

        assertEquals(0, code);
        server.verify(postRequestedFor(urlEqualTo("/v1/pools/" + poolId + "/allocations"))
                .withHeader("X-API-Key", equalTo("test-key"))
                .withHeader("Idempotency-Key", equalTo("leaf-1"))
                .withRequestBody(containing("\"prefixLength\":26"))
                .withRequestBody(containing("\"owner\":\"team-net\"")));
        assertTrue(stdout().contains("10.0.0.0/26"));
    }

    @Test
    void allocateByExactCidr() {
        String poolId = "22222222-2222-2222-2222-222222222222";
        server.stubFor(post(urlEqualTo("/v1/pools/" + poolId + "/allocations"))
                .willReturn(aResponse()
                        .withStatus(201)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""
                                {"id":"44444444-4444-4444-4444-444444444444",
                                 "poolId":"%s","cidr":"10.0.1.0/26",
                                 "owner":"team-net","status":"ACTIVE"}
                                """.formatted(poolId))));

        int code = run("allocate", "--pool", poolId, "--cidr", "10.0.1.0/26",
                "--owner", "team-net", "--format", "json");

        assertEquals(0, code);
        server.verify(postRequestedFor(urlEqualTo("/v1/pools/" + poolId + "/allocations"))
                .withRequestBody(containing("\"cidr\":\"10.0.1.0/26\"")));
    }

    @Test
    void releaseLookupFreeBlocksAndAudit() {
        String allocId = "55555555-5555-5555-5555-555555555555";
        String poolId = "22222222-2222-2222-2222-222222222222";

        server.stubFor(delete(urlEqualTo("/v1/allocations/" + allocId))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""
                                {"id":"%s","status":"COOLING"}
                                """.formatted(allocId))));
        server.stubFor(get(urlPathEqualTo("/v1/allocations"))
                .withQueryParam("ip", equalTo("10.0.1.10"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""
                                {"id":"%s","cidr":"10.0.1.0/26","owner":"team-net"}
                                """.formatted(allocId))));
        server.stubFor(get(urlEqualTo("/v1/pools/" + poolId + "/free-blocks"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""
                                [{"start":"10.0.0.64","endExclusive":"10.1.0.0","addressCount":65472}]
                                """)));
        server.stubFor(get(urlPathEqualTo("/v1/pools/" + poolId + "/audit"))
                .withQueryParam("limit", equalTo("10"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""
                                [{"eventType":"POOL_CREATED","poolId":"%s"}]
                                """.formatted(poolId))));

        assertEquals(0, run("release", allocId, "--format", "json"));
        assertEquals(0, run("lookup", "--ip", "10.0.1.10", "--format", "json"));
        assertEquals(0, run("free-blocks", poolId, "--format", "json"));
        assertEquals(0, run("audit", "pool", poolId, "--limit", "10", "--format", "json"));

        server.verify(deleteRequestedFor(urlEqualTo("/v1/allocations/" + allocId))
                .withHeader("X-API-Key", equalTo("test-key")));
        server.verify(getRequestedFor(urlPathEqualTo("/v1/allocations"))
                .withQueryParam("ip", equalTo("10.0.1.10")));
        assertTrue(stdout().contains("COOLING"));
        assertTrue(stdout().contains("10.0.0.64"));
        assertTrue(stdout().contains("POOL_CREATED"));
    }

    @Test
    void httpErrorExitsNonZero() {
        String poolId = "22222222-2222-2222-2222-222222222222";
        server.stubFor(get(urlEqualTo("/v1/pools/" + poolId))
                .willReturn(aResponse()
                        .withStatus(404)
                        .withHeader("Content-Type", "application/problem+json")
                        .withBody("""
                                {"title":"Pool not found","status":404,
                                 "detail":"No pool with id %s"}
                                """.formatted(poolId))));

        int code = run("pool", "get", poolId);
        assertEquals(1, code);
        assertTrue(stderr().contains("HTTP 404"));
        assertTrue(stderr().contains("Pool not found"));
    }

    private int run(String... args) {
        String[] full = new String[args.length + 4];
        full[0] = "--base-url";
        full[1] = "http://localhost:" + server.port();
        full[2] = "--api-key";
        full[3] = "test-key";
        System.arraycopy(args, 0, full, 4, args.length);
        return new CommandLine(new IpamCli())
                .setExecutionExceptionHandler(new CliExceptionHandler())
                .execute(full);
    }

    private String stdout() {
        return capturedOut.toString(StandardCharsets.UTF_8);
    }

    private String stderr() {
        return capturedErr.toString(StandardCharsets.UTF_8);
    }
}
