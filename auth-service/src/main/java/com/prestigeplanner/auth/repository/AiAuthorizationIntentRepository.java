package com.prestigeplanner.auth.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class AiAuthorizationIntentRepository {
    public record Intent(UUID id, UUID userId, String client, String requestHash, Instant expiresAt,
                         Instant revokedAt, int accessVersion, String runId, List<String> allowedScopes) {
        public Intent(UUID id, UUID userId, String client, String requestHash, Instant expiresAt, Instant revokedAt, int accessVersion) {
            this(id, userId, client, requestHash, expiresAt, revokedAt, accessVersion, null, List.of());
        }
    }
    public record RevokeKey(String hash, String response) {}
    private final JdbcTemplate jdbc;
    public AiAuthorizationIntentRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public void insert(UUID id, UUID userId, String runId, String feature, List<String> scopes,
                       String constraints, String client, String hash, Instant expires) {
        jdbc.update(connection -> {
            var ps = connection.prepareStatement("""
                insert into ai_authorization_intents
                (id,user_id,run_id,feature,allowed_scopes,resource_constraints,created_by_client,request_hash,expires_at)
                values (?,?,?,?,?,cast(? as jsonb),?,?,?) on conflict (run_id) do nothing
                """);
            ps.setObject(1,id); ps.setObject(2,userId); ps.setString(3,runId); ps.setString(4,feature);
            ps.setArray(5, connection.createArrayOf("text", scopes.toArray())); ps.setString(6,constraints);
            ps.setString(7,client); ps.setString(8,hash); ps.setTimestamp(9,Timestamp.from(expires));
            return ps;
        });
    }
    private Optional<Intent> find(String sql, Object value) {
        return jdbc.query(sql, (rs, row) -> new Intent(rs.getObject("id", UUID.class),
                rs.getObject("user_id", UUID.class), rs.getString("created_by_client"), rs.getString("request_hash"),
                rs.getTimestamp("expires_at").toInstant(), rs.getTimestamp("revoked_at") == null ? null :
                rs.getTimestamp("revoked_at").toInstant(), rs.getInt("access_version"), rs.getString("run_id"),
                List.of((String[]) rs.getArray("allowed_scopes").getArray())), value).stream().findFirst();
    }
    public Optional<Intent> byRun(String runId) { return find("select * from ai_authorization_intents where run_id = ?", runId); }
    public Optional<Intent> byId(UUID id) { return find("select * from ai_authorization_intents where id = ?", id); }
    public Optional<Intent> lock(UUID id) { return find("select * from ai_authorization_intents where id = ? for update", id); }
    public void revoke(UUID id, String reason, Instant now) {
        jdbc.update("update ai_authorization_intents set revoked_at=?, revoke_reason=?, access_version=access_version+1, updated_at=? where id=? and revoked_at is null",
                Timestamp.from(now), reason, Timestamp.from(now), id);
    }
    public RevokeKey lockKey(String client, String key, String hash, Instant expires) {
        jdbc.update("insert into ai_authorization_revoke_idempotency(client,idempotency_key,request_hash,expires_at) values (?,?,?,?) on conflict do nothing",
                client,key,hash,Timestamp.from(expires));
        return jdbc.queryForObject("select request_hash, response::text from ai_authorization_revoke_idempotency where client=? and idempotency_key=? for update",
                (rs, row) -> new RevokeKey(rs.getString(1),rs.getString(2)),client,key);
    }
    public void saveResponse(String client, String key, String response) {
        jdbc.update("update ai_authorization_revoke_idempotency set response=cast(? as jsonb) where client=? and idempotency_key=?", response,client,key);
    }
}
