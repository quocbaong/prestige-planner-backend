package com.prestigeplanner.user.repository;

import com.prestigeplanner.user.entity.VendorProfile;
import com.prestigeplanner.user.entity.UpgradeRequest;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;
import java.util.Optional;
import java.util.UUID;

public interface VendorProfileRepository extends JpaRepository<VendorProfile, UUID> {
    Optional<VendorProfile> findByUserId(UUID userId);
    boolean existsByUserId(UUID userId);

    @Modifying
    @Transactional
    @Query(value = "insert into vendor_profiles (id, user_id) values (:id, :userId) on conflict (user_id) do nothing", nativeQuery = true)
    int insertIfAbsent(@Param("id") UUID id, @Param("userId") UUID userId);

    default void create(UUID userId) {
        insertIfAbsent(UUID.randomUUID(), userId);
    }

    @Modifying
    @Transactional
    @Query("update VendorProfile p set p.bankName = :bankName, p.bankAccount = :bankAccount, p.bankOwner = :bankOwner, p.updatedAt = CURRENT_TIMESTAMP where p.userId = :userId")
    int updateBankAccount(@Param("userId") UUID userId, @Param("bankName") String bankName,
                          @Param("bankAccount") String bankAccount, @Param("bankOwner") String bankOwner);

    @Modifying
    @Query("update VendorProfile p set p.verified = false where p.userId = :userId")
    int clearVerification(@Param("userId") UUID userId);

    default void copyApproved(UUID userId, UpgradeRequest request) {
        VendorProfile profile = findByUserId(userId).orElseThrow();
        if (request.getLegalName() != null) profile.setBusinessName(request.getLegalName());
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
