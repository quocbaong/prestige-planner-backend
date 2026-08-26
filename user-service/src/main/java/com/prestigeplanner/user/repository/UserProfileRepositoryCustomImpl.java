package com.prestigeplanner.user.repository;

import com.prestigeplanner.user.dto.request.UpdateProfileRequest;
import com.prestigeplanner.user.entity.UserProfile;

import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Optional;
import java.util.UUID;
import java.util.List;
import com.prestigeplanner.user.dto.response.NotificationRecipientResponse;

public class UserProfileRepositoryCustomImpl implements UserProfileRepositoryCustom {
    private final JdbcTemplate jdbc;

    public UserProfileRepositoryCustomImpl(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<UserProfile> find(UUID id) {
        return jdbc
                .query(
                        """
select u.user_id,u.email,coalesce(a.display_name,o.company_name),u.role,u.is_verified,
       coalesce(a.phone,o.phone),o.website,coalesce(a.address,o.bio)
from user_profiles u left join attendee_profiles a on a.user_id=u.user_id
left join organizer_profiles o on o.user_id=u.user_id where u.user_id=?
""",
                        (rs, n) ->
                                new UserProfile(
                                        rs.getObject(1, UUID.class),
                                        rs.getString(2),
                                        rs.getString(3),
                                        rs.getString(4),
                                        rs.getBoolean(5),
                                        rs.getString(6),
                                        rs.getString(7),
                                        rs.getString(8)),
                        id)
                .stream()
                .findFirst();
    }

    public void create(UUID id, String email, String role, boolean verified) {
        jdbc.update(
                "insert into user_profiles(user_id,email,role,is_verified) values (?,?,?,?) on"
                        + " conflict(user_id) do nothing",
                id,
                email,
                role,
                verified);
    }

    public void updateVerified(UUID id, boolean verified) {
        jdbc.update(
                "update user_profiles set is_verified=?,updated_at=now() where user_id=?",
                verified,
                id);
    }

    public void update(UUID id, UpdateProfileRequest r) {
        String role =
                jdbc.queryForObject(
                        "select role from user_profiles where user_id=?", String.class, id);
        if ("ORGANIZER".equals(role)) {
            jdbc.update(
                    "update organizer_profiles set"
                        + " company_name=coalesce(?,company_name),phone=coalesce(?,phone),website=coalesce(?,website),bio=coalesce(?,bio),updated_at=now()"
                        + " where user_id=?",
                    r.getFullName(),
                    r.getPhone(),
                    r.getWebsite(),
                    r.getAddress(),
                    id);
        } else {
            jdbc.update(
                    "update attendee_profiles set"
                        + " display_name=coalesce(?,display_name),phone=coalesce(?,phone),updated_at=now()"
                        + " where user_id=?",
                    r.getFullName(),
                    r.getPhone(),
                    id);
        }
    }

    @Override
    public List<NotificationRecipientResponse> notificationRecipients(String target) {
        String role = "ORGANIZER".equalsIgnoreCase(target) || "ATTENDEE".equalsIgnoreCase(target) ? target.toUpperCase() : null;
        String sql = "select u.user_id,u.email,coalesce(a.display_name,o.company_name,u.email),u.role "
                + "from user_profiles u left join attendee_profiles a on a.user_id=u.user_id "
                + "left join organizer_profiles o on o.user_id=u.user_id "
                + (role == null ? "" : "where u.role=? ") + "order by u.user_id";
        return role == null ? jdbc.query(sql, (rs,n) -> new NotificationRecipientResponse(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4)))
                : jdbc.query(sql, (rs,n) -> new NotificationRecipientResponse(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4)), role);
    }
}
