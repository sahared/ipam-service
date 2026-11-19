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
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class AllocationRepository {

    private static final String SELECT_COLUMNS =
            """
            id, pool_id, cidr::text AS cidr, owner, reason, ticket,
            idempotency_key, status, released_at, reusable_after, created_at, updated_at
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

    public Optional<Allocation> findByPoolAndIdempotencyKey(UUID poolId, String idempotencyKey) {
        List<Allocation> rows = jdbc.query(
                """
                SELECT %s FROM allocation
                WHERE pool_id = :poolId AND idempotency_key = :idempotencyKey
                """.formatted(SELECT_COLUMNS),
                new MapSqlParameterSource()
                        .addValue("poolId", poolId)
                        .addValue("idempotencyKey", idempotencyKey),
                (rs, rowNum) -> mapAllocation(rs));
        return rows.stream().findFirst();
    }

    public Optional<Allocation> findActiveByIp(String ip) {
        List<Allocation> rows = jdbc.query(
                """
                SELECT %s FROM allocation
                WHERE status = 'ACTIVE'
                  AND cidr >>= CAST(:ip AS inet)
                ORDER BY masklen(cidr) DESC, created_at ASC
                LIMIT 1
                """.formatted(SELECT_COLUMNS),
                new MapSqlParameterSource("ip", ip),
                (rs, rowNum) -> mapAllocation(rs));
        return rows.stream().findFirst();
    }

    /**
     * Live + cooling CIDRs that still occupy pool space (status &lt;&gt; RELEASED).
     */
    public List<String> findOccupyingCidrs(UUID poolId) {
        return jdbc.query(
                """
                SELECT cidr::text AS cidr FROM allocation
                WHERE pool_id = :poolId AND status <> 'RELEASED'
                ORDER BY cidr
                """,
                new MapSqlParameterSource("poolId", poolId),
                (rs, rowNum) -> rs.getString("cidr"));
    }

    /**
     * Flip expired COOLING rows to RELEASED so GiST EXCLUDE frees the space.
     *
     * @return number of rows expired
     */
    public int expireCooldown(UUID poolId, Instant now) {
        return jdbc.update(
                """
                UPDATE allocation
                SET status = 'RELEASED',
                    updated_at = :now
                WHERE pool_id = :poolId
                  AND status = 'COOLING'
                  AND reusable_after IS NOT NULL
                  AND reusable_after <= :now
                """,
                new MapSqlParameterSource()
                        .addValue("poolId", poolId)
                        .addValue("now", Timestamp.from(now)));
    }

    public Allocation insert(
            UUID poolId,
            String cidr,
            String owner,
            String reason,
            String ticket,
            String idempotencyKey) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("poolId", poolId)
                .addValue("cidr", cidr)
                .addValue("owner", owner)
                .addValue("reason", reason)
                .addValue("ticket", ticket)
                .addValue("idempotencyKey", idempotencyKey);
        try {
            return jdbc.queryForObject(
                    """
                    INSERT INTO allocation
                        (pool_id, cidr, owner, reason, ticket, idempotency_key)
                    VALUES
                        (:poolId, CAST(:cidr AS cidr), :owner, :reason, :ticket, :idempotencyKey)
                    RETURNING id, pool_id, cidr::text AS cidr, owner, reason, ticket,
                              idempotency_key, status, released_at, reusable_after,
                              created_at, updated_at
                    """,
                    params,
                    (rs, rowNum) -> mapAllocation(rs));
        } catch (DataAccessException ex) {
            if (isUniqueIdempotencyViolation(ex)) {
                throw new DuplicateKeyException("idempotency key conflict", ex);
            }
            if (isExclusionViolation(ex)) {
                throw new DataIntegrityViolationException("allocation overlap", ex);
            }
            throw ex;
        }
    }

    public Allocation release(UUID id, String nextStatus, Instant releasedAt, Instant reusableAfter) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("id", id)
                .addValue("status", nextStatus)
                .addValue("releasedAt", Timestamp.from(releasedAt))
                .addValue(
                        "reusableAfter",
                        reusableAfter == null ? null : Timestamp.from(reusableAfter));
        List<Allocation> rows = jdbc.query(
                """
                UPDATE allocation
                SET status = :status,
                    released_at = :releasedAt,
                    reusable_after = :reusableAfter,
                    updated_at = :releasedAt
                WHERE id = :id AND status = 'ACTIVE'
                RETURNING id, pool_id, cidr::text AS cidr, owner, reason, ticket,
                          idempotency_key, status, released_at, reusable_after,
                          created_at, updated_at
                """,
                params,
                (rs, rowNum) -> mapAllocation(rs));
        return rows.isEmpty() ? null : rows.getFirst();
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

    /**
     * Count of overlapping live (+ cooling) allocation pairs in a pool.
     * Correctness invariant: must be {@code 0} after any concurrent allocate storm.
     */
    public int countOverlappingLivePairs(UUID poolId) {
        Integer count = jdbc.queryForObject(
                """
                SELECT COUNT(*) FROM allocation a1
                JOIN allocation a2
                  ON a1.pool_id = a2.pool_id
                 AND a1.id < a2.id
                 AND a1.status <> 'RELEASED'
                 AND a2.status <> 'RELEASED'
                 AND a1.cidr && a2.cidr
                WHERE a1.pool_id = :poolId
                """,
                new MapSqlParameterSource("poolId", poolId),
                Integer.class);
        return count == null ? 0 : count;
    }

    public int countOccupying(UUID poolId) {
        Integer count = jdbc.queryForObject(
                """
                SELECT COUNT(*) FROM allocation
                WHERE pool_id = :poolId AND status <> 'RELEASED'
                """,
                new MapSqlParameterSource("poolId", poolId),
                Integer.class);
        return count == null ? 0 : count;
    }

    static boolean isExclusionViolation(DataAccessException ex) {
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

    private static boolean isUniqueIdempotencyViolation(DataAccessException ex) {
        Throwable cause = ex.getMostSpecificCause();
        String sqlState = null;
        if (cause instanceof java.sql.SQLException sqlEx) {
            sqlState = sqlEx.getSQLState();
        }
        String message = cause != null ? cause.getMessage() : ex.getMessage();
        return "23505".equals(sqlState)
                || (message != null && message.contains("allocation_pool_idempotency_key_uidx"));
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
                toInstant(rs.getTimestamp("released_at")),
                toInstant(rs.getTimestamp("reusable_after")),
                toInstant(rs.getTimestamp("created_at")),
                toInstant(rs.getTimestamp("updated_at")));
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
