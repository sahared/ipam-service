package com.sahared.ipam.audit;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class AuditRepository {

    private static final String SELECT_COLUMNS =
            """
            id, event_type, pool_id, allocation_id, actor, reason, ticket, detail, created_at
            """;

    private final NamedParameterJdbcTemplate jdbc;

    public AuditRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public AuditEvent insert(
            AuditEventType eventType,
            UUID poolId,
            UUID allocationId,
            String actor,
            String reason,
            String ticket,
            String detail) {
        return jdbc.queryForObject(
                """
                INSERT INTO audit_event
                    (event_type, pool_id, allocation_id, actor, reason, ticket, detail)
                VALUES
                    (:eventType, :poolId, :allocationId, :actor, :reason, :ticket, :detail)
                RETURNING id, event_type, pool_id, allocation_id, actor, reason, ticket,
                          detail, created_at
                """,
                new MapSqlParameterSource()
                        .addValue("eventType", eventType.name())
                        .addValue("poolId", poolId)
                        .addValue("allocationId", allocationId)
                        .addValue("actor", actor)
                        .addValue("reason", reason)
                        .addValue("ticket", ticket)
                        .addValue("detail", detail),
                (rs, rowNum) -> mapEvent(rs));
    }

    public List<AuditEvent> findByPoolId(UUID poolId, int limit) {
        return jdbc.query(
                """
                SELECT %s FROM audit_event
                WHERE pool_id = :poolId
                ORDER BY created_at DESC, id DESC
                LIMIT :limit
                """.formatted(SELECT_COLUMNS),
                new MapSqlParameterSource()
                        .addValue("poolId", poolId)
                        .addValue("limit", Math.max(1, Math.min(limit, 500))),
                (rs, rowNum) -> mapEvent(rs));
    }

    public List<AuditEvent> findByAllocationId(UUID allocationId, int limit) {
        return jdbc.query(
                """
                SELECT %s FROM audit_event
                WHERE allocation_id = :allocationId
                ORDER BY created_at DESC, id DESC
                LIMIT :limit
                """.formatted(SELECT_COLUMNS),
                new MapSqlParameterSource()
                        .addValue("allocationId", allocationId)
                        .addValue("limit", Math.max(1, Math.min(limit, 500))),
                (rs, rowNum) -> mapEvent(rs));
    }

    private static AuditEvent mapEvent(ResultSet rs) throws SQLException {
        return new AuditEvent(
                rs.getObject("id", UUID.class),
                AuditEventType.valueOf(rs.getString("event_type")),
                rs.getObject("pool_id", UUID.class),
                rs.getObject("allocation_id", UUID.class),
                rs.getString("actor"),
                rs.getString("reason"),
                rs.getString("ticket"),
                rs.getString("detail"),
                toInstant(rs.getTimestamp("created_at")));
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
