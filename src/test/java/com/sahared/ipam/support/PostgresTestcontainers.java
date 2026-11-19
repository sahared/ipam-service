package com.sahared.ipam.support;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Shared Postgres 16 Testcontainer for integration tests.
 * Never use H2 for allocator/constraint tests — no cidr/GiST.
 */
public final class PostgresTestcontainers {

    private static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>(DockerImageName.parse("postgres:16-alpine"))
                    .withDatabaseName("ipam")
                    .withUsername("ipam")
                    .withPassword("ipam")
                    // Headroom for stress suites (Hikari pools) + ad-hoc psql.
                    .withCommand("postgres", "-c", "max_connections=200", "-c", "fsync=off");

    static {
        POSTGRES.start();
    }

    private PostgresTestcontainers() {
    }

    public static void registerDatasource(DynamicPropertyRegistry registry) {
        ensureRunning();
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("ipam.api-key", () -> "test-api-key");
    }

    public static PostgreSQLContainer<?> container() {
        ensureRunning();
        return POSTGRES;
    }

    private static void ensureRunning() {
        if (!POSTGRES.isRunning()) {
            POSTGRES.start();
        }
    }
}
