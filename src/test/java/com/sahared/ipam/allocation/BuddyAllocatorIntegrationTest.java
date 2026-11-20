package com.sahared.ipam.allocation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sahared.ipam.allocator.AllocatorStrategyType;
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
class BuddyAllocatorIntegrationTest {

    private static final String API_KEY = "test-api-key";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        PostgresTestcontainers.registerDatasource(registry);
        registry.add("ipam.allocator.strategy", () -> "buddy");
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private AllocationService allocationService;

    @BeforeEach
    void cleanDatabase() {
        jdbcTemplate.execute("TRUNCATE allocation, pool CASCADE");
    }

    @Test
    void wiresBuddyAllocatorStrategy() {
        assertThat(allocationService.allocationAlgorithm().type())
                .isEqualTo(AllocatorStrategyType.BUDDY);
    }

    @Test
    void allocateBySizeUsesBuddySplits() throws Exception {
        String poolId = createPool("""
                {"name":"buddy-pool","cidr":"10.50.0.0/24","cooldownSeconds":0}
                """);

        mockMvc.perform(post("/v1/pools/{id}/allocations", poolId)
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"prefixLength":26,"owner":"a"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.cidr").value("10.50.0.0/26"));

        mockMvc.perform(post("/v1/pools/{id}/allocations", poolId)
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"prefixLength":26,"owner":"b"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.cidr").value("10.50.0.64/26"));

        mockMvc.perform(post("/v1/pools/{id}/allocations", poolId)
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"prefixLength":25,"owner":"c"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.cidr").value("10.50.0.128/25"));
    }

    @Test
    void releaseCoalesceAllowsLargerBuddyAllocation() throws Exception {
        String poolId = createPool("""
                {"name":"buddy-coalesce","cidr":"10.51.0.0/24","cooldownSeconds":0}
                """);

        String a = allocateSize(poolId, 26, "a");
        String b = allocateSize(poolId, 26, "b");
        assertThat(cidrOf(a)).isEqualTo("10.51.0.0/26");
        assertThat(cidrOf(b)).isEqualTo("10.51.0.64/26");

        // Both lower buddies held → next /25 takes the upper half
        mockMvc.perform(post("/v1/pools/{id}/allocations", poolId)
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"prefixLength":25,"owner":"upper"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.cidr").value("10.51.0.128/25"));

        // Release the upper /25 and both lower /26s → full pool free and coalesced
        release(cidrAllocationId("10.51.0.128/25"));
        release(a);
        release(b);

        mockMvc.perform(post("/v1/pools/{id}/allocations", poolId)
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"prefixLength":24,"owner":"whole"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.cidr").value("10.51.0.0/24"));
    }

    @Test
    void coolingBlocksBuddyCoalesceUntilExpired() throws Exception {
        String poolId = createPool("""
                {"name":"buddy-cool","cidr":"10.52.0.0/24","cooldownSeconds":3600}
                """);

        // Fill the pool with four /26s (buddy tree leaves).
        String a = allocateSize(poolId, 26, "a"); // 10.52.0.0/26
        String b = allocateSize(poolId, 26, "b"); // 10.52.0.64/26
        String c = allocateSize(poolId, 26, "c"); // 10.52.0.128/26
        String d = allocateSize(poolId, 26, "d"); // 10.52.0.192/26
        assertThat(cidrOf(a)).isEqualTo("10.52.0.0/26");
        assertThat(cidrOf(b)).isEqualTo("10.52.0.64/26");
        assertThat(cidrOf(c)).isEqualTo("10.52.0.128/26");
        assertThat(cidrOf(d)).isEqualTo("10.52.0.192/26");

        mockMvc.perform(delete("/v1/allocations/{id}", a)
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COOLING"));
        mockMvc.perform(delete("/v1/allocations/{id}", b)
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COOLING"));

        // Lower half still cooling → cannot coalesce into /25 at .0; upper still active.
        mockMvc.perform(post("/v1/pools/{id}/allocations", poolId)
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"prefixLength":25,"owner":"nope"}
                                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.title").value("Pool exhausted"));

        jdbcTemplate.update(
                "UPDATE allocation SET reusable_after = now() - interval '1 second' "
                        + "WHERE id IN (?::uuid, ?::uuid) AND status = 'COOLING'",
                a,
                b);

        mockMvc.perform(post("/v1/pools/{id}/allocations", poolId)
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"prefixLength":25,"owner":"coalesced"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.cidr").value("10.52.0.0/25"));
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

    private void release(String allocationId) throws Exception {
        mockMvc.perform(delete("/v1/allocations/{id}", allocationId)
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY))
                .andExpect(status().isOk());
    }

    private String cidrOf(String allocationId) {
        return jdbcTemplate.queryForObject(
                "SELECT cidr::text FROM allocation WHERE id = ?::uuid",
                String.class,
                allocationId);
    }

    private String cidrAllocationId(String cidr) {
        return jdbcTemplate.queryForObject(
                "SELECT id::text FROM allocation WHERE cidr = CAST(? AS cidr) AND status = 'ACTIVE'",
                String.class,
                cidr);
    }
}
