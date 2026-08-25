package com.prestigeplanner.user.repository;

import com.prestigeplanner.user.dto.response.FeedbackRowResponse;

import lombok.RequiredArgsConstructor;

import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.UUID;

@RequiredArgsConstructor
public class FeedbackRepositoryCustomImpl implements FeedbackRepositoryCustom {
    private final JdbcTemplate jdbc;

    @Override
    public List<FeedbackRowResponse> findRows() {
        return jdbc.query(
                "select"
                    + " f.id,f.category,f.message,f.status,f.admin_reply,f.created_at,f.subject,coalesce(u.email,'')"
                    + " from feedbacks f left join user_profiles u on u.user_id=f.user_id order by"
                    + " f.created_at desc",
                (rs, rowNum) ->
                        new FeedbackRowResponse(
                                rs.getObject(1, UUID.class),
                                rs.getString(2),
                                rs.getString(3),
                                rs.getString(4),
                                rs.getString(5),
                                rs.getTimestamp(6).toInstant(),
                                rs.getString(7),
                                rs.getString(8)));
    }

    @Override
    public void createSeed(String name, String message, String category) {
        jdbc.update(
                "insert into feedbacks(id,subject,message,category,status) values"
                    + " (?,?,?,?,'PENDING')",
                UUID.randomUUID(),
                name,
                message,
                category);
    }

    @Override
    public int resolve(UUID id, String action, String reply) {
        return jdbc.update(
                "update feedbacks set status='RESOLVED',admin_reply=case when ? in ('REPLY','WARN')"
                    + " then ? else admin_reply end,resolved_at=now(),updated_at=now() where id=?",
                action,
                reply,
                id);
    }
}
