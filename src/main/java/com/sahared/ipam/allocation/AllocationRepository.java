package com.sahared.ipam.allocation;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class AllocationRepository {

    private static final String SELECT_COLUMNS =
            """
            id, pool_id, cidr::text AS cidr, owner, reason, ticket,
            idempotency_key, status, created_at, updated_at
            """;

    private final NamedParameterJdbcTemplate jdbc;

    public AllocationRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Allocation> findById(UUID id) {
        List<Allocation> rows = jdbc.query(
                "SELECT " + SELECT_COLUMNS + " FROM allocation WHERE id = :id",
                new MapSqlParameterSource("id", id),
                (rs, rowNum) -> mapAllocation(rs));
        return rows.stream().findFirst();
    }

    public Optional<Allocation> findActiveByIp(String ip) {
        List<Allocation> rows = jdbc.query(
                """
                SELECT %s FROM allocation
                WHERE status <> 'RELEASED'
                  AND cidr >>= CAST(:ip AS inet)
                ORDER BY masklen(cidr) DESC, created_at ASC
                LIMIT 1
                """.formatted(SELECT_COLUMNS),
                new MapSqlParameterSource("ip", ip),
                (rs, rowNum) -> mapAllocation(rs));
        return rows.stream().findFirst();
    }

    public Allocation insert(
            UUID poolId,
            String cidr,
            String owner,
            String reason,
            String ticket) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("poolId", poolId)
                .addValue("cidr", cidr)
                .addValue("owner", owner)
                .addValue("reason", reason)
                .addValue("ticket", ticket);
        try {
            return jdbc.queryForObject(
                    """
                    INSERT INTO allocation (pool_id, cidr, owner, reason, ticket)
                    VALUES (:poolId, CAST(:cidr AS cidr), :owner, :reason, :ticket)
                    RETURNING id, pool_id, cidr::text AS cidr, owner, reason, ticket,
                              idempotency_key, status, created_at, updated_at
                    """,
                    params,
                    (rs, rowNum) -> mapAllocation(rs));
        } catch (DataAccessException ex) {
            if (isExclusionViolation(ex)) {
                throw new DataIntegrityViolationException("allocation overlap", ex);
            }
            throw ex;
        }
    }

    /**
     * Direct insert used by integration tests to prove the GiST exclusion fires
     * even when the application layer is bypassed.
     */
    public void insertRaw(UUID poolId, String cidr, String owner) {
        jdbc.update(
                """
                INSERT INTO allocation (pool_id, cidr, owner)
                VALUES (:poolId, CAST(:cidr AS cidr), :owner)
                """,
                new MapSqlParameterSource()
                        .addValue("poolId", poolId)
                        .addValue("cidr", cidr)
                        .addValue("owner", owner));
    }

    private static boolean isExclusionViolation(DataAccessException ex) {
        Throwable cause = ex.getMostSpecificCause();
        String sqlState = null;
        if (cause instanceof java.sql.SQLException sqlEx) {
            sqlState = sqlEx.getSQLState();
        }
        String message = cause != null ? cause.getMessage() : ex.getMessage();
        return "23P01".equals(sqlState)
                || (message != null
                        && (message.contains("exclusion")
                                || message.contains("allocation_no_overlap")));
    }

    private static Allocation mapAllocation(ResultSet rs) throws SQLException {
        return new Allocation(
                rs.getObject("id", UUID.class),
                rs.getObject("pool_id", UUID.class),
                rs.getString("cidr"),
                rs.getString("owner"),
                rs.getString("reason"),
                rs.getString("ticket"),
                rs.getString("idempotency_key"),
                rs.getString("status"),
                toInstant(rs.getTimestamp("created_at")),
                toInstant(rs.getTimestamp("updated_at")));
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
