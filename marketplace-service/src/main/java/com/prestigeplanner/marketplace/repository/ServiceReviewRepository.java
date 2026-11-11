package com.prestigeplanner.marketplace.repository;

import com.prestigeplanner.marketplace.entity.ServiceReview;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface ServiceReviewRepository extends JpaRepository<ServiceReview, String> {
    List<ServiceReview> findByServiceIdOrderByCreatedAtDesc(String serviceId);
    List<ServiceReview> findByVendorIdOrderByCreatedAtDesc(String vendorId);
    Optional<ServiceReview> findByBookingId(String bookingId);
}

