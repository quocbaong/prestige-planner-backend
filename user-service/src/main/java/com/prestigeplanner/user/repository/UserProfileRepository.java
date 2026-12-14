package com.prestigeplanner.user.repository;

import com.prestigeplanner.user.dto.request.UpdateProfileRequest;
import com.prestigeplanner.user.dto.response.NotificationRecipientResponse;
import com.prestigeplanner.user.entity.UserProfile;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface UserProfileRepository extends JpaRepository<UserProfile, UUID> {
    @Query(value = """
            select u.user_id as id,
                   u.email as email,
                   case when u.role = 'ORGANIZER' then coalesce(o.company_name, a.display_name) else coalesce(a.display_name, o.company_name) end as full_name,
                   u.role as role,
                   u.status as status,
                   u.is_verified as verified,
                   u.created_at as created_at,
                   u.updated_at as updated_at,
                   case when u.role = 'ORGANIZER' then coalesce(o.phone, a.phone) when u.role = 'VENDOR' then coalesce(a.phone, v.phone, o.phone) else coalesce(a.phone, o.phone) end as phone,
                   o.website as website,
                   case when u.role = 'ORGANIZER' then coalesce(o.address, a.address) when u.role = 'VENDOR' then coalesce(a.address, v.address, o.address) else coalesce(a.address, o.address) end as address,
                   case when u.role = 'VENDOR' then coalesce(v.tax_code, o.tax_code) else o.tax_code end as tax_code,
                   case when u.role = 'VENDOR' then coalesce(v.representative, o.representative) else o.representative end as representative,
                   o.category as category,
                   a.date_of_birth as dob,
                   a.gender as gender,
                   a.interests as interests,
                   a.department as department,
                   case when u.role = 'ORGANIZER' then coalesce(o.bio, a.bio) else coalesce(a.bio, o.bio) end as bio
              from user_profiles u
              left join attendee_profiles a on a.user_id = u.user_id
              left join organizer_profiles o on o.user_id = u.user_id
              left join vendor_profiles v on v.user_id = u.user_id
             where u.user_id = :id
            """, nativeQuery = true)
    Optional<UserProfileProjection> findProfileViewById(@Param("id") UUID id);

    @Query(value = """
            select u.user_id as id,
                   u.email as email,
                   coalesce(case when u.role = 'ORGANIZER' then coalesce(o.company_name, a.display_name) else coalesce(a.display_name, o.company_name) end, u.email) as full_name,
                   u.role as role,
                   u.status as status,
                   u.is_verified as verified,
                   u.created_at as created_at,
                   u.updated_at as updated_at,
                   case when u.role = 'ORGANIZER' then coalesce(o.phone, a.phone) when u.role = 'VENDOR' then coalesce(a.phone, v.phone, o.phone) else coalesce(a.phone, o.phone) end as phone,
                   o.website as website,
                   case when u.role = 'ORGANIZER' then coalesce(o.address, a.address) when u.role = 'VENDOR' then coalesce(a.address, v.address, o.address) else coalesce(a.address, o.address) end as address,
                   case when u.role = 'VENDOR' then coalesce(v.tax_code, o.tax_code) else o.tax_code end as tax_code,
                   case when u.role = 'VENDOR' then coalesce(v.representative, o.representative) else o.representative end as representative,
                   o.category as category,
                   a.date_of_birth as dob,
                   a.gender as gender,
                   a.interests as interests,
                   a.department as department,
                   case when u.role = 'ORGANIZER' then coalesce(o.bio, a.bio) else coalesce(a.bio, o.bio) end as bio
              from user_profiles u
              left join attendee_profiles a on a.user_id = u.user_id
              left join organizer_profiles o on o.user_id = u.user_id
              left join vendor_profiles v on v.user_id = u.user_id
             order by u.updated_at desc nulls last, u.user_id desc
            """, nativeQuery = true)
    List<UserProfileProjection> findAllProfileViews();

    default List<UserProfile> findAllProfiles() {
        return findAllProfileViews().stream().map(UserProfileRepository::toEntity).toList();
    }

    @Modifying
    @Transactional
    @Query(value = """
            insert into user_profiles(user_id, email, role, is_verified)
            values (:id, :email, :role, :verified)
            on conflict (user_id) do nothing
            """, nativeQuery = true)
    int insertIfAbsent(
            @Param("id") UUID id,
            @Param("email") String email,
            @Param("role") String role,
            @Param("verified") boolean verified);

    default void create(UUID id, String email, String role, boolean verified) {
        insertIfAbsent(id, email, role, verified);
    }

    @Modifying
    @Transactional
    @Query("update UserProfile u set u.verified = :verified, u.updatedAt = CURRENT_TIMESTAMP where u.id = :id")
    int updateVerifiedById(@Param("id") UUID id, @Param("verified") boolean verified);

    default void updateVerified(UUID id, boolean verified) {
        updateVerifiedById(id, verified);
    }

    @Modifying
    @Transactional
    @Query("update UserProfile u set u.role = :role, u.updatedAt = CURRENT_TIMESTAMP where u.id = :id")
    int updateRole(@Param("id") UUID id, @Param("role") String role);

    @Modifying
    @Transactional
    @Query("update UserProfile u set u.status = :status, u.updatedAt = CURRENT_TIMESTAMP where u.id = :id")
    int updateStatus(@Param("id") UUID id, @Param("status") String status);

    @Query("select u.role from UserProfile u where u.id = :id")
    String findRoleById(@Param("id") UUID id);

    @Modifying
    @Transactional
    @Query("""
            update OrganizerProfile p
               set p.companyName = coalesce(:fullName, p.companyName),
                   p.phone = coalesce(:phone, p.phone),
                   p.website = coalesce(:website, p.website),
                   p.address = coalesce(:address, p.address),
                   p.taxCode = coalesce(:taxCode, p.taxCode),
                   p.representative = coalesce(:representative, p.representative),
                   p.category = coalesce(:category, p.category),
                   p.bio = coalesce(:bio, p.bio),
                   p.updatedAt = CURRENT_TIMESTAMP
             where p.userId = :id
            """)
    int updateOrganizerProfile(
            @Param("id") UUID id,
            @Param("fullName") String fullName,
            @Param("phone") String phone,
            @Param("website") String website,
            @Param("address") String address,
            @Param("taxCode") String taxCode,
            @Param("representative") String representative,
            @Param("category") String category,
            @Param("bio") String bio);

    @Modifying
    @Transactional
    @Query("""
            update AttendeeProfile p
               set p.displayName = coalesce(:fullName, p.displayName),
                   p.phone = coalesce(:phone, p.phone),
                   p.address = coalesce(:address, p.address),
                   p.dateOfBirth = coalesce(:dob, p.dateOfBirth),
                   p.gender = coalesce(:gender, p.gender),
                   p.interests = coalesce(:interests, p.interests),
                   p.department = coalesce(:department, p.department),
                   p.bio = coalesce(:bio, p.bio),
                   p.updatedAt = CURRENT_TIMESTAMP
             where p.userId = :id
            """)
    int updateAttendeeProfile(
            @Param("id") UUID id,
            @Param("fullName") String fullName,
            @Param("phone") String phone,
            @Param("address") String address,
            @Param("dob") java.time.LocalDate dob,
            @Param("gender") String gender,
            @Param("interests") String interests,
            @Param("department") String department,
            @Param("bio") String bio);

    @Transactional
    default void update(UUID id, UpdateProfileRequest request) {
        if ("ORGANIZER".equals(findRoleById(id))) {
            updateOrganizerProfile(
                    id,
                    request.getFullName(),
                    request.getPhone(),
                    request.getWebsite(),
                    request.getAddress(),
                    request.getTaxCode(),
                    request.getRepresentative(),
                    request.getCategory(),
                    request.getBio());
        } else {
            updateAttendeeProfile(
                    id,
                    request.getFullName(),
                    request.getPhone(),
                    request.getAddress(),
                    request.getDob(),
                    request.getGender(),
                    request.getInterests(),
                    request.getDepartment(),
                    request.getBio());
        }
    }

    @Query(value = """
            select u.user_id as id,
                   u.email as email,
                   coalesce(case when u.role = 'ORGANIZER' then coalesce(o.company_name, a.display_name) else coalesce(a.display_name, o.company_name) end, u.email) as full_name,
                   u.role as role
              from user_profiles u
              left join attendee_profiles a on a.user_id = u.user_id
              left join organizer_profiles o on o.user_id = u.user_id
             order by u.user_id
            """, nativeQuery = true)
    List<NotificationRecipientProjection> findAllRecipientViews();

    @Query(value = """
            select u.user_id as id,
                   u.email as email,
                   coalesce(case when u.role = 'ORGANIZER' then coalesce(o.company_name, a.display_name) else coalesce(a.display_name, o.company_name) end, u.email) as full_name,
                   u.role as role
              from user_profiles u
              left join attendee_profiles a on a.user_id = u.user_id
              left join organizer_profiles o on o.user_id = u.user_id
             where u.role = :role
             order by u.user_id
            """, nativeQuery = true)
    List<NotificationRecipientProjection> findRecipientViewsByRole(@Param("role") String role);

    default Optional<UserProfile> find(UUID id) {
        return findProfileViewById(id).map(UserProfileRepository::toEntity);
    }

    default List<NotificationRecipientResponse> notificationRecipients(String target) {
        String normalized = target == null ? "" : target.toUpperCase();
        List<NotificationRecipientProjection> views =
                "ORGANIZER".equals(normalized) || "ATTENDEE".equals(normalized) || "ADMIN".equals(normalized)
                        ? findRecipientViewsByRole(normalized)
                        : findAllRecipientViews();
        return views.stream()
                .map(v -> new NotificationRecipientResponse(v.getId(), v.getEmail(), v.getFullName(), v.getRole()))
                .toList();
    }

    private static UserProfile toEntity(UserProfileProjection view) {
        return UserProfile.builder()
                .id(view.getId())
                .email(view.getEmail())
                .fullName(view.getFullName())
                .role(view.getRole())
                .status(view.getStatus())
                .verified(view.getVerified())
                .createdAt(view.getCreatedAt())
                .updatedAt(view.getUpdatedAt())
                .phone(view.getPhone())
                .website(view.getWebsite())
                .address(view.getAddress())
                .taxCode(view.getTaxCode())
                .representative(view.getRepresentative())
                .category(view.getCategory())
                .dob(view.getDob())
                .gender(view.getGender())
                .interests(view.getInterests())
                .department(view.getDepartment())
                .bio(view.getBio())
                .build();
    }

    interface UserProfileProjection {
        UUID getId();
        String getEmail();
        String getFullName();
        String getRole();
        String getStatus();
        Boolean getVerified();
        java.time.Instant getCreatedAt();
        java.time.Instant getUpdatedAt();
        String getPhone();
        String getWebsite();
        String getAddress();
        String getTaxCode();
        String getRepresentative();
        String getCategory();
        java.time.LocalDate getDob();
        String getGender();
        String getInterests();
        String getDepartment();
        String getBio();
    }

    interface NotificationRecipientProjection {
        UUID getId();
        String getEmail();
        String getFullName();
        String getRole();
    }
}
