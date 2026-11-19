package com.sahared.ipam.allocation;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sahared.ipam.pool.CreatePoolRequest;
import com.sahared.ipam.pool.Pool;
import com.sahared.ipam.pool.PoolService;
import com.sahared.ipam.support.PostgresTestcontainers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Proves the GiST exclusion constraint rejects overlapping allocation inserts
 * even when the application allocate path is bypassed.
 */
@SpringBootTest
class AllocationExclusionConstraintTest {

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        PostgresTestcontainers.registerDatasource(registry);
    }

    @Autowired
    private PoolService poolService;

    @Autowired
    private AllocationRepository allocationRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void cleanDatabase() {
        jdbcTemplate.execute("TRUNCATE allocation, pool CASCADE");
    }

    @Test
    void exclusionConstraintRejectsOverlappingInserts() {
        Pool pool = poolService.create(new CreatePoolRequest(
                "exclusion-pool", "10.20.0.0/16", null, 0));

        allocationRepository.insertRaw(pool.id(), "10.20.1.0/24", "owner-a");

        assertThatThrownBy(() ->
                        allocationRepository.insertRaw(pool.id(), "10.20.1.128/25", "owner-b"))
                .isInstanceOf(DataAccessException.class)
                .satisfies(ex -> {
                    Throwable cause = ((DataAccessException) ex).getMostSpecificCause();
                    org.assertj.core.api.Assertions.assertThat(cause)
                            .isInstanceOf(java.sql.SQLException.class);
                    org.assertj.core.api.Assertions.assertThat(
                                    ((java.sql.SQLException) cause).getSQLState())
                            .isEqualTo("23P01");
                    org.assertj.core.api.Assertions.assertThat(cause.getMessage())
                            .containsIgnoringCase("exclusion");
                });
    }

    @Test
    void equalCidrAlsoRejected() {
        Pool pool = poolService.create(new CreatePoolRequest(
                "equal-cidr-pool", "10.21.0.0/16", null, 0));

        allocationRepository.insertRaw(pool.id(), "10.21.1.0/24", "owner-a");

        assertThatThrownBy(() ->
                        allocationRepository.insertRaw(pool.id(), "10.21.1.0/24", "owner-b"))
                .isInstanceOf(DataAccessException.class);
    }
}
