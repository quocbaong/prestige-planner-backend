package com.prestigeplanner.marketplace.repository;

import com.prestigeplanner.marketplace.entity.ServiceProposal;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface ServiceProposalRepository extends JpaRepository<ServiceProposal, String> {

    List<ServiceProposal> findByRequestIdOrderByCreatedAtDesc(String requestId);

    List<ServiceProposal> findByVendorIdOrderByCreatedAtDesc(String vendorId);

    int countByRequestId(String requestId);
}

