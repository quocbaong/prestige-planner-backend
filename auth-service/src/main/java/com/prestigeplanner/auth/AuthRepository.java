package com.prestigeplanner.auth;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Repository
class AuthRepository {
    final JdbcTemplate jdbc;
    AuthRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }
    boolean existsEmail(String email) { return Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from auth_credentials where lower(email)=lower(?))", Boolean.class, email)); }
    Optional<Credential> byEmail(String email) { return jdbc.query("select user_id,email,password_hash,role,is_verified,is_active from auth_credentials where lower(email)=lower(?)",
            (rs,n)->new Credential(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3),rs.getString(4),rs.getBoolean(5),rs.getBoolean(6)), email).stream().findFirst(); }
    Optional<Credential> byId(UUID id) { return jdbc.query("select user_id,email,password_hash,role,is_verified,is_active from auth_credentials where user_id=?",
            (rs,n)->new Credential(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3),rs.getString(4),rs.getBoolean(5),rs.getBoolean(6)), id).stream().findFirst(); }
    void insert(Credential c) { jdbc.update("insert into auth_credentials(user_id,email,password_hash,role,is_verified,is_active) values (?,?,?,?,?,?)",c.userId(),c.email(),c.passwordHash(),c.role(),c.verified(),c.active()); }
    void verified(String email) { jdbc.update("update auth_credentials set is_verified=true,updated_at=now() where lower(email)=lower(?)",email); }
    void password(UUID userId,String hash) { jdbc.update("update auth_credentials set password_hash=?,updated_at=now() where user_id=?",hash,userId); }
    void audit(String email, UUID id, boolean ok) { jdbc.update("insert into login_audit(email,user_id,succeeded) values (?,?,?)",email,id,ok); }
    void session(UUID id,UUID userId,String hash,Instant expires) { jdbc.update("insert into refresh_sessions(id,user_id,token_hash,expires_at) values (?,?,?,?)",id,userId,hash,java.sql.Timestamp.from(expires)); }
    Optional<UUID> validSession(String hash,String legacyRaw) { return jdbc.query("select user_id from refresh_sessions where (token_hash=? or token_hash=?) and is_revoked=false and expires_at>now()",(rs,n)->rs.getObject(1,UUID.class),hash,legacyRaw).stream().findFirst(); }
    void revokeToken(String hash,String legacyRaw) { jdbc.update("update refresh_sessions set is_revoked=true,revoked_at=now() where token_hash in (?,?)",hash,legacyRaw); }
    void revokeUser(UUID userId) { jdbc.update("update refresh_sessions set is_revoked=true,revoked_at=now() where user_id=? and is_revoked=false",userId); }
    void outbox(UUID eventId,String type,UUID aggregateId,String payload) { jdbc.update("insert into auth_outbox(event_id,event_type,aggregate_id,payload) values (?,?,?,cast(? as jsonb))",eventId,type,aggregateId,payload); }
}
