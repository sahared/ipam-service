package com.sahared.ipam.pool;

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
public class PoolRepository {

    private static final String SELECT_COLUMNS =
            "id, parent_id, cidr::text AS cidr, name, version, cooldown_seconds, created_at, updated_at";

    private final NamedParameterJdbcTemplate jdbc;

    public PoolRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Pool> findById(UUID id) {
        List<Pool> rows = jdbc.query(
                "SELECT " + SELECT_COLUMNS + " FROM pool WHERE id = :id",
                new MapSqlParameterSource("id", id),
                (rs, rowNum) -> mapPool(rs));
        return rows.stream().findFirst();
    }

    /**
     * Row-lock the pool for the remainder of the current transaction
     * ({@code SELECT … FOR UPDATE}). Used by {@code PessimisticLockStrategy}.
     *
     * @return true if the row exists and was locked
     */
    public boolean lockForUpdate(UUID id) {
        List<UUID> rows = jdbc.query(
                "SELECT id FROM pool WHERE id = :id FOR UPDATE",
                new MapSqlParameterSource("id", id),
                (rs, rowNum) -> rs.getObject("id", UUID.class));
        return !rows.isEmpty();
    }

    public List<Pool> findChildren(UUID parentId) {
        return jdbc.query(
                "SELECT " + SELECT_COLUMNS + " FROM pool WHERE parent_id = :parentId ORDER BY cidr",
                new MapSqlParameterSource("parentId", parentId),
                (rs, rowNum) -> mapPool(rs));
    }

    public List<Pool> findRoots() {
        return jdbc.query(
                "SELECT " + SELECT_COLUMNS + " FROM pool WHERE parent_id IS NULL ORDER BY cidr",
                new MapSqlParameterSource(),
                (rs, rowNum) -> mapPool(rs));
    }

    public boolean overlapsSiblings(UUID parentId, String cidr) {
        if (parentId == null) {
            Integer count = jdbc.queryForObject(
                    """
                    SELECT COUNT(*) FROM pool
                    WHERE parent_id IS NULL AND cidr && CAST(:cidr AS cidr)
                    """,
                    new MapSqlParameterSource("cidr", cidr),
                    Integer.class);
            return count != null && count > 0;
        }
        Integer count = jdbc.queryForObject(
                """
                SELECT COUNT(*) FROM pool
                WHERE parent_id = :parentId AND cidr && CAST(:cidr AS cidr)
                """,
                new MapSqlParameterSource()
                        .addValue("parentId", parentId)
                        .addValue("cidr", cidr),
                Integer.class);
        return count != null && count > 0;
    }

    public Pool insert(UUID parentId, String cidr, String name, int cooldownSeconds) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("parentId", parentId)
                .addValue("cidr", cidr)
                .addValue("name", name)
                .addValue("cooldownSeconds", cooldownSeconds);
        try {
            return jdbc.queryForObject(
                    """
                    INSERT INTO pool (parent_id, cidr, name, cooldown_seconds)
                    VALUES (:parentId, CAST(:cidr AS cidr), :name, :cooldownSeconds)
                    RETURNING id, parent_id, cidr::text AS cidr, name, version,
                              cooldown_seconds, created_at, updated_at
                    """,
                    params,
                    (rs, rowNum) -> mapPool(rs));
        } catch (DataAccessException ex) {
            if (isExclusionViolation(ex)) {
                throw new DataIntegrityViolationException("pool overlap", ex);
            }
            throw ex;
        }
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
                                || message.contains("pool_sibling_no_overlap")));
    }

    private static Pool mapPool(ResultSet rs) throws SQLException {
        return new Pool(
                rs.getObject("id", UUID.class),
                rs.getObject("parent_id", UUID.class),
                rs.getString("cidr"),
                rs.getString("name"),
                rs.getLong("version"),
                rs.getInt("cooldown_seconds"),
                toInstant(rs.getTimestamp("created_at")),
                toInstant(rs.getTimestamp("updated_at")));
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
