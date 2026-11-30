package com.prestigeplanner.event.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class EventIdempotencyRepository {
    private final JdbcTemplate jdbc;

    public boolean claim(UUID actor, String operation, String key, String hash) {
        // A concurrent insert waits for the first transaction to commit or roll back.
        return jdbc.update("""
                INSERT INTO event_idempotency_keys (actor_id, operation, idem_key, request_hash)
                VALUES (?, ?, ?, ?)
                ON CONFLICT (actor_id, operation, idem_key) DO NOTHING
                """, actor, operation, key, hash) == 1;
    }

    public Entry get(UUID actor, String operation, String key) {
        return jdbc.queryForObject("""
                SELECT request_hash, resource_id FROM event_idempotency_keys
                WHERE actor_id = ? AND operation = ? AND idem_key = ?
                """, (rs, row) -> new Entry(rs.getString("request_hash"),
                rs.getObject("resource_id", UUID.class)), actor, operation, key);
    }

    public void complete(UUID actor, String operation, String key, UUID resourceId) {
        int updated = jdbc.update("""
                UPDATE event_idempotency_keys SET resource_id = ?
                WHERE actor_id = ? AND operation = ? AND idem_key = ?
                """, resourceId, actor, operation, key);
        if (updated != 1) throw new IllegalStateException("Idempotency claim was not found");
    }

    public record Entry(String requestHash, UUID resourceId) {}
}
