package com.sahared.ipam.allocation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sahared.ipam.config.ApiKeyAuthFilter;
import com.sahared.ipam.support.PostgresTestcontainers;
import java.math.BigInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
class Ipv6AllocationIntegrationTest {

    private static final String API_KEY = "test-api-key";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        PostgresTestcontainers.registerDatasource(registry);
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void cleanDatabase() {
        jdbcTemplate.execute("TRUNCATE audit_event, allocation, pool CASCADE");
    }

    @Test
    void ipv6RackStyleAllocateBySizeReleaseAndLookup() throws Exception {
        String poolId = createPool("""
                {"name":"dc1-v6","cidr":"2001:db8:a::/48","cooldownSeconds":0}
                """);

        mockMvc.perform(post("/v1/pools/{id}/allocations", poolId)
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .header("Idempotency-Key", "rack-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"prefixLength":64,"owner":"rack-a","reason":"leaf /64"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.cidr").value("2001:db8:a::/64"))
                .andExpect(jsonPath("$.status").value("ACTIVE"));

        mockMvc.perform(post("/v1/pools/{id}/allocations", poolId)
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"prefixLength":64,"owner":"rack-b"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.cidr").value("2001:db8:a:1::/64"));

        mockMvc.perform(post("/v1/pools/{id}/allocations", poolId)
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"cidr":"2001:db8:a:10::/64","owner":"rack-static"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.cidr").value("2001:db8:a:10::/64"));

        mockMvc.perform(get("/v1/allocations").param("ip", "2001:db8:a:10::1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.owner").value("rack-static"))
                .andExpect(jsonPath("$.cidr").value("2001:db8:a:10::/64"));

        MvcResult free = mockMvc.perform(get("/v1/pools/{id}/free-blocks", poolId))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode freeBlocks = objectMapper.readTree(free.getResponse().getContentAsString());
        assertThat(freeBlocks.isArray()).isTrue();
        assertThat(freeBlocks.size()).isGreaterThanOrEqualTo(1);
        // First free gap starts after 2001:db8:a::/64 and before :10 (with :1 occupied)
        assertThat(freeBlocks.get(0).get("start").asText()).isEqualTo("2001:db8:a:2::");

        mockMvc.perform(get("/v1/pools/{id}/utilization", poolId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.poolAddressCount").value(new BigInteger("2").pow(80)))
                .andExpect(jsonPath("$.allocatedAddressCount")
                        .value(new BigInteger("2").pow(64).multiply(BigInteger.valueOf(3))));

        // Idempotent replay
        mockMvc.perform(post("/v1/pools/{id}/allocations", poolId)
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .header("Idempotency-Key", "rack-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"prefixLength":64,"owner":"rack-a","reason":"leaf /64"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cidr").value("2001:db8:a::/64"));
    }

    @Test
    void rejectMixedFamilyAllocationAndChildPool() throws Exception {
        String v6Pool = createPool("""
                {"name":"v6-root","cidr":"2001:db8:b::/48"}
                """);
        String v4Pool = createPool("""
                {"name":"v4-root","cidr":"10.80.0.0/16"}
                """);

        mockMvc.perform(post("/v1/pools/{id}/allocations", v6Pool)
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"cidr":"10.80.1.0/24","owner":"bad"}
                                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.title").value("Address family mismatch"));

        mockMvc.perform(post("/v1/pools/{id}/allocations", v4Pool)
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"cidr":"2001:db8:b::/64","owner":"bad"}
                                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.title").value("Address family mismatch"));

        mockMvc.perform(post("/v1/pools")
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"mixed-child","cidr":"10.80.1.0/24","parentId":"%s"}
                                """.formatted(v6Pool)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.title").value("Address family mismatch"));
    }

    @Test
    void ipv6ChildPoolAndRelease() throws Exception {
        String rootId = createPool("""
                {"name":"v6-fabric","cidr":"2001:db8::/32"}
                """);
        MvcResult child = mockMvc.perform(post("/v1/pools")
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"pod-1","cidr":"2001:db8:c:1000::/52","parentId":"%s"}
                                """.formatted(rootId)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.cidr").value("2001:db8:c:1000::/52"))
                .andReturn();
        String childId = objectMapper.readTree(child.getResponse().getContentAsString())
                .get("id")
                .asText();

        MvcResult alloc = mockMvc.perform(post("/v1/pools/{id}/allocations", childId)
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"prefixLength":64,"owner":"rack"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.cidr").value("2001:db8:c:1000::/64"))
                .andReturn();
        String allocationId = objectMapper
                .readTree(alloc.getResponse().getContentAsString())
                .get("id")
                .asText();

        mockMvc.perform(delete("/v1/allocations/{id}", allocationId)
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RELEASED"));

        mockMvc.perform(post("/v1/pools/{id}/allocations", childId)
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"prefixLength":64,"owner":"rack-reuse"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.cidr").value("2001:db8:c:1000::/64"));
    }

    private String createPool(String body) throws Exception {
        MvcResult result = mockMvc.perform(post("/v1/pools")
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString())
                .get("id")
                .asText();
    }
}
