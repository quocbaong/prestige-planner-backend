package com.prestigeplanner.marketplace.repository;

import com.prestigeplanner.marketplace.entity.ServicePackage;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface ServicePackageRepository extends JpaRepository<ServicePackage, String>, JpaSpecificationExecutor<ServicePackage> {

    List<ServicePackage> findByStatusOrderByCreatedAtDesc(String status);

    List<ServicePackage> findByVendorIdOrderByCreatedAtDesc(String vendorId);

    List<ServicePackage> findByCategoryIdOrderByCreatedAtDesc(String categoryId);

    List<ServicePackage> findAllByOrderByCreatedAtDesc();

    long countByStatus(String status);
}
