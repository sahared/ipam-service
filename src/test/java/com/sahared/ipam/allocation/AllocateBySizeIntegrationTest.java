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
import com.sahared.ipam.pool.PoolController;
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
class AllocateBySizeIntegrationTest {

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
        jdbcTemplate.execute("TRUNCATE allocation, pool CASCADE");
    }

    @Test
    void allocateByPrefixLengthUsesFirstFit() throws Exception {
        String poolId = createPool("""
                {"name":"size-pool","cidr":"10.30.0.0/24"}
                """);

        mockMvc.perform(post("/v1/pools/{id}/allocations", poolId)
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"prefixLength":26,"owner":"team-a","reason":"first"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.cidr").value("10.30.0.0/26"))
                .andExpect(jsonPath("$.status").value("ACTIVE"));

        mockMvc.perform(post("/v1/pools/{id}/allocations", poolId)
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"prefixLength":26,"owner":"team-b"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.cidr").value("10.30.0.64/26"));

        mockMvc.perform(get("/v1/pools/{id}/free-blocks", poolId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].start").value("10.30.0.128"))
                .andExpect(jsonPath("$[0].endExclusive").value("10.30.1.0"))
                .andExpect(jsonPath("$[0].addressCount").value(128));
    }

    @Test
    void poolExhaustedReturns422() throws Exception {
        String poolId = createPool("""
                {"name":"tiny","cidr":"10.31.0.0/30"}
                """);

        mockMvc.perform(post("/v1/pools/{id}/allocations", poolId)
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"prefixLength":30,"owner":"one"}
                                """))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/v1/pools/{id}/allocations", poolId)
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"prefixLength":30,"owner":"two"}
                                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.title").value("Pool exhausted"));
    }

    @Test
    void releaseWithZeroCooldownFreesImmediately() throws Exception {
        String poolId = createPool("""
                {"name":"cooldown-zero","cidr":"10.32.0.0/28","cooldownSeconds":0}
                """);

        String allocationId = allocateSize(poolId, 30, "owner");
        mockMvc.perform(delete("/v1/allocations/{id}", allocationId)
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RELEASED"));

        mockMvc.perform(post("/v1/pools/{id}/allocations", poolId)
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"prefixLength":30,"owner":"reuse"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.cidr").value("10.32.0.0/30"));
    }

    @Test
    void releaseCooldownHoldsSpaceUntilReusableAfter() throws Exception {
        String poolId = createPool("""
                {"name":"cooldown-pool","cidr":"10.33.0.0/28","cooldownSeconds":3600}
                """);

        String allocationId = allocateSize(poolId, 30, "owner");
        mockMvc.perform(delete("/v1/allocations/{id}", allocationId)
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COOLING"))
                .andExpect(jsonPath("$.reusableAfter").exists());

        // Still cooling: next /30 should skip .0 and take .4
        mockMvc.perform(post("/v1/pools/{id}/allocations", poolId)
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"prefixLength":30,"owner":"other"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.cidr").value("10.33.0.4/30"));

        // Expire cooldown via DB so the next allocate flips COOLING → RELEASED.
        jdbcTemplate.update(
                "UPDATE allocation SET reusable_after = now() - interval '1 second' "
                        + "WHERE id = ?::uuid AND status = 'COOLING'",
                allocationId);

        mockMvc.perform(post("/v1/pools/{id}/allocations", poolId)
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"prefixLength":30,"owner":"reuse"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.cidr").value("10.33.0.0/30"));
    }

    @Test
    void idempotentRetryReturnsOriginalAllocation() throws Exception {
        String poolId = createPool("""
                {"name":"idem-pool","cidr":"10.34.0.0/24"}
                """);

        MvcResult first = mockMvc.perform(post("/v1/pools/{id}/allocations", poolId)
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .header(PoolController.IDEMPOTENCY_KEY_HEADER, "alloc-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"prefixLength":26,"owner":"team-idem","reason":"once"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.cidr").value("10.34.0.0/26"))
                .andReturn();

        JsonNode firstBody = objectMapper.readTree(first.getResponse().getContentAsString());
        String id = firstBody.get("id").asText();

        MvcResult replay = mockMvc.perform(post("/v1/pools/{id}/allocations", poolId)
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .header(PoolController.IDEMPOTENCY_KEY_HEADER, "alloc-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"prefixLength":26,"owner":"team-idem","reason":"retry"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id))
                .andExpect(jsonPath("$.cidr").value("10.34.0.0/26"))
                .andExpect(jsonPath("$.owner").value("team-idem"))
                .andReturn();

        assertThat(replay.getResponse().getContentAsString())
                .isEqualTo(first.getResponse().getContentAsString());

        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM allocation WHERE idempotency_key = 'alloc-1'",
                Integer.class);
        assertThat(count).isEqualTo(1);
    }

    @Test
    void exactCidrStillWorksAlongsideSizeAllocate() throws Exception {
        String poolId = createPool("""
                {"name":"mixed","cidr":"10.35.0.0/24"}
                """);

        mockMvc.perform(post("/v1/pools/{id}/allocations", poolId)
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"cidr":"10.35.0.128/26","owner":"exact"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.cidr").value("10.35.0.128/26"));

        mockMvc.perform(post("/v1/pools/{id}/allocations", poolId)
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"prefixLength":26,"owner":"size"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.cidr").value("10.35.0.0/26"));
    }

    private String createPool(String json) throws Exception {
        MvcResult result = mockMvc.perform(post("/v1/pools")
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString())
                .get("id")
                .asText();
    }

    private String allocateSize(String poolId, int prefixLength, String owner) throws Exception {
        MvcResult result = mockMvc.perform(post("/v1/pools/{id}/allocations", poolId)
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"prefixLength":%d,"owner":"%s"}
                                """.formatted(prefixLength, owner)))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString())
                .get("id")
                .asText();
    }
}
