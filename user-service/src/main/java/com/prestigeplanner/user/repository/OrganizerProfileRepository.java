package com.prestigeplanner.user.repository;

import com.prestigeplanner.user.entity.OrganizerProfile;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface OrganizerProfileRepository extends JpaRepository<OrganizerProfile, UUID> {
    boolean existsByUserId(UUID userId);

    Optional<OrganizerProfile> findByUserId(UUID userId);

    @Modifying
    @Query("""
            update OrganizerProfile p set p.bankName = :bankName, p.bankAccount = :bankAccount,
                p.bankOwner = :bankOwner, p.updatedAt = CURRENT_TIMESTAMP where p.userId = :userId
            """)
    int updateBankAccount(@Param("userId") UUID userId, @Param("bankName") String bankName,
                          @Param("bankAccount") String bankAccount, @Param("bankOwner") String bankOwner);

    default void create(UUID userId, String companyName) {
        if (!existsByUserId(userId)) {
            save(
                    OrganizerProfile.builder()
                            .id(UUID.randomUUID())
                            .userId(userId)
                            .companyName(companyName)
                            .build());
        }
    }
}
