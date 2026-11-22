package com.prestigeplanner.user.repository;

import com.prestigeplanner.user.entity.OrganizerProfile;
import com.prestigeplanner.user.entity.UpgradeRequest;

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

    @Modifying
    @Query("update OrganizerProfile p set p.verified = false where p.userId = :userId")
    int clearVerification(@Param("userId") UUID userId);

    default void copyApproved(UUID userId, UpgradeRequest request) {
        OrganizerProfile profile = findByUserId(userId).orElseThrow();
        if (request.getLegalName() != null) profile.setCompanyName(request.getLegalName());
        if (request.getTaxCode() != null) profile.setTaxCode(request.getTaxCode());
        if (request.getRepresentativeName() != null) profile.setRepresentative(request.getRepresentativeName());
        if (request.getPhone() != null) profile.setPhone(request.getPhone());
        if (request.getAddress() != null) profile.setAddress(request.getAddress());
        if (request.getBankName() != null) profile.setBankName(request.getBankName());
        if (request.getBankAccountNumber() != null) profile.setBankAccount(request.getBankAccountNumber());
        if (request.getBankAccountName() != null) profile.setBankOwner(request.getBankAccountName());
        profile.setVerified(true);
        save(profile);
    }
}
