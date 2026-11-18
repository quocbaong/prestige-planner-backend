package com.prestigeplanner.marketplace.repository;

import com.prestigeplanner.marketplace.entity.ServiceRequest;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface ServiceRequestRepository extends JpaRepository<ServiceRequest, String> {

    List<ServiceRequest> findByOrganizerIdOrderByCreatedAtDesc(String organizerId);

    List<ServiceRequest> findByStatusOrderByCreatedAtDesc(String status);

    List<ServiceRequest> findAllByOrderByCreatedAtDesc();
}

