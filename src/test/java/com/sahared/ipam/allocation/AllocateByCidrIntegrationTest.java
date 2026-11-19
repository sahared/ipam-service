package com.sahared.ipam.allocation;

import static org.assertj.core.api.Assertions.assertThat;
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
class AllocateByCidrIntegrationTest {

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
    void happyPathAllocateByCidrAndWhoOwnsLookup() throws Exception {
        String poolId = createPool("""
                {"name":"fabric-root","cidr":"10.0.0.0/8"}
                """);

        MvcResult allocate = mockMvc.perform(post("/v1/pools/{id}/allocations", poolId)
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "cidr": "10.0.1.0/24",
                                  "owner": "team-networking",
                                  "reason": "pod leaf",
                                  "ticket": "NET-100"
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.cidr").value("10.0.1.0/24"))
                .andExpect(jsonPath("$.owner").value("team-networking"))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.poolId").value(poolId))
                .andReturn();

        JsonNode body = objectMapper.readTree(allocate.getResponse().getContentAsString());
        assertThat(body.get("id").asText()).isNotBlank();

        mockMvc.perform(get("/v1/allocations").param("ip", "10.0.1.50"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cidr").value("10.0.1.0/24"))
                .andExpect(jsonPath("$.owner").value("team-networking"));
    }

    @Test
    void allocateOutsidePoolReturns422() throws Exception {
        String poolId = createPool("""
                {"name":"small-pool","cidr":"10.1.0.0/16"}
                """);

        mockMvc.perform(post("/v1/pools/{id}/allocations", poolId)
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"cidr":"10.2.0.0/24","owner":"team-x"}
                                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.title").value("CIDR outside pool"));
    }

    @Test
    void overlappingAllocateReturns409() throws Exception {
        String poolId = createPool("""
                {"name":"overlap-pool","cidr":"10.2.0.0/16"}
                """);

        mockMvc.perform(post("/v1/pools/{id}/allocations", poolId)
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"cidr":"10.2.1.0/24","owner":"first"}
                                """))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/v1/pools/{id}/allocations", poolId)
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"cidr":"10.2.1.0/25","owner":"second"}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.title").value("Allocation overlap"));
    }

    @Test
    void mutatingEndpointRequiresApiKey() throws Exception {
        mockMvc.perform(post("/v1/pools")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"no-key","cidr":"10.3.0.0/16"}
                                """))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void createChildPoolAndGetPool() throws Exception {
        String rootId = createPool("""
                {"name":"region","cidr":"10.10.0.0/16","cooldownSeconds":0}
                """);

        MvcResult child = mockMvc.perform(post("/v1/pools")
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name":"pod-a",
                                  "cidr":"10.10.1.0/24",
                                  "parentId":"%s"
                                }
                                """.formatted(rootId)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.parentId").value(rootId))
                .andExpect(jsonPath("$.cidr").value("10.10.1.0/24"))
                .andExpect(jsonPath("$.cooldownSeconds").value(0))
                .andReturn();

        String childId = objectMapper.readTree(child.getResponse().getContentAsString())
                .get("id")
                .asText();

        mockMvc.perform(get("/v1/pools/{id}", childId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("pod-a"))
                .andExpect(jsonPath("$.parentId").value(rootId));

        // child outside parent
        mockMvc.perform(post("/v1/pools")
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name":"bad-child",
                                  "cidr":"10.11.0.0/24",
                                  "parentId":"%s"
                                }
                                """.formatted(rootId)))
                .andExpect(status().isUnprocessableEntity());

        // sibling overlap
        mockMvc.perform(post("/v1/pools")
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name":"pod-overlap",
                                  "cidr":"10.10.1.0/25",
                                  "parentId":"%s"
                                }
                                """.formatted(rootId)))
                .andExpect(status().isConflict());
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
}
