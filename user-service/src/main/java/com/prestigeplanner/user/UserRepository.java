package com.prestigeplanner.user;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.util.Optional;
import java.util.UUID;

@Repository
class UserRepository {
    private final JdbcTemplate jdbc;
    UserRepository(JdbcTemplate jdbc){this.jdbc=jdbc;}
    Optional<UserResponse> find(UUID id){return jdbc.query("""
        select u.user_id,u.email,coalesce(a.display_name,o.company_name),u.role,u.is_verified,
               coalesce(a.phone,o.phone),o.website,coalesce(a.address,o.bio)
        from user_profiles u left join attendee_profiles a on a.user_id=u.user_id
        left join organizer_profiles o on o.user_id=u.user_id where u.user_id=?
        """,(rs,n)->new UserResponse(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3),rs.getString(4),rs.getBoolean(5),rs.getString(6),rs.getString(7),rs.getString(8)),id).stream().findFirst();}
    void update(UUID id,UpdateProfileRequest r){String role=jdbc.queryForObject("select role from user_profiles where user_id=?",String.class,id);if("ORGANIZER".equals(role)){jdbc.update("update organizer_profiles set company_name=coalesce(?,company_name),phone=coalesce(?,phone),website=coalesce(?,website),bio=coalesce(?,bio),updated_at=now() where user_id=?",r.fullName(),r.phone(),r.website(),r.address(),id);}else{jdbc.update("update attendee_profiles set display_name=coalesce(?,display_name),phone=coalesce(?,phone),updated_at=now() where user_id=?",r.fullName(),r.phone(),id);}}
}
