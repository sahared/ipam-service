package com.sahared.ipam.audit;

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
class AuditAndUtilizationIntegrationTest {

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
    void poolCreateAllocateReleaseWriteAuditAndUtilization() throws Exception {
        MvcResult poolResult = mockMvc.perform(post("/v1/pools")
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"obs-pool","cidr":"10.50.0.0/24"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.utilization.utilizationPercent").value(0.0))
                .andExpect(jsonPath("$.utilization.fragmentationIndex").value(0.0))
                .andReturn();

        String poolId = objectMapper.readTree(poolResult.getResponse().getContentAsString())
                .get("id")
                .asText();

        mockMvc.perform(get("/v1/pools/{id}/audit", poolId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].eventType").value("POOL_CREATED"))
                .andExpect(jsonPath("$[0].actor").value("api"));

        MvcResult allocResult = mockMvc.perform(post("/v1/pools/{id}/allocations", poolId)
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .header("Idempotency-Key", "obs-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"prefixLength":25,"owner":"team-obs","reason":"half","ticket":"OBS-1"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.cidr").value("10.50.0.0/25"))
                .andReturn();

        String allocationId = objectMapper
                .readTree(allocResult.getResponse().getContentAsString())
                .get("id")
                .asText();

        mockMvc.perform(get("/v1/pools/{id}", poolId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.utilization.utilizationPercent").value(50.0))
                .andExpect(jsonPath("$.utilization.allocatedAddressCount").value(128))
                .andExpect(jsonPath("$.utilization.largestFreeBlockPrefixLength").value(25));

        mockMvc.perform(get("/v1/pools/{id}/utilization", poolId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.utilizationPercent").value(50.0));

        mockMvc.perform(get("/v1/pools/{id}/audit", poolId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].eventType").value("ALLOCATION_CREATED"))
                .andExpect(jsonPath("$[0].actor").value("team-obs"))
                .andExpect(jsonPath("$[0].ticket").value("OBS-1"))
                .andExpect(jsonPath("$[1].eventType").value("POOL_CREATED"));

        mockMvc.perform(get("/v1/allocations/{id}/audit", allocationId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].eventType").value("ALLOCATION_CREATED"))
                .andExpect(jsonPath("$[0].allocationId").value(allocationId));

        mockMvc.perform(delete("/v1/allocations/{id}", allocationId)
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RELEASED"));

        mockMvc.perform(get("/v1/allocations/{id}/audit", allocationId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].eventType").value("ALLOCATION_RELEASED"))
                .andExpect(jsonPath("$[1].eventType").value("ALLOCATION_CREATED"));

        mockMvc.perform(get("/v1/pools/{id}/utilization", poolId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.utilizationPercent").value(0.0));

        Integer auditRows = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_event WHERE pool_id = ?",
                Integer.class,
                java.util.UUID.fromString(poolId));
        assertThat(auditRows).isEqualTo(3);
    }

    @Test
    void highUtilizationEmitsAlertCounterAndPrometheusEndpoint() throws Exception {
        // /28 pool = 16 addresses; allocate /29 (8) + /30 (4) + /31 (2) = 14 → 87.5%
        MvcResult poolResult = mockMvc.perform(post("/v1/pools")
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"hot-pool","cidr":"10.60.0.0/28"}
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        String poolId = objectMapper.readTree(poolResult.getResponse().getContentAsString())
                .get("id")
                .asText();

        allocate(poolId, 29, "a");
        allocate(poolId, 30, "b");
        allocate(poolId, 31, "c");

        MvcResult util = mockMvc.perform(get("/v1/pools/{id}/utilization", poolId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.utilizationPercent").value(87.5))
                .andReturn();
        JsonNode body = objectMapper.readTree(util.getResponse().getContentAsString());
        assertThat(body.get("utilizationPercent").asDouble()).isGreaterThanOrEqualTo(80.0);

        MvcResult scrape = mockMvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isOk())
                .andReturn();
        String metrics = scrape.getResponse().getContentAsString();
        assertThat(metrics).contains("ipam_allocation_total");
        assertThat(metrics).contains("ipam_pool_utilization_percent");
        assertThat(metrics).contains("ipam_pool_utilization_high_total");
        assertThat(metrics).contains("strategy=");
    }

    private void allocate(String poolId, int prefixLength, String owner) throws Exception {
        mockMvc.perform(post("/v1/pools/{id}/allocations", poolId)
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"prefixLength":%d,"owner":"%s"}
                                """.formatted(prefixLength, owner)))
                .andExpect(status().isCreated());
    }
}
