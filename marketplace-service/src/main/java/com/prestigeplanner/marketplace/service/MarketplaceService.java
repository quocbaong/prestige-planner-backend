package com.prestigeplanner.marketplace.service;

import com.prestigeplanner.marketplace.dto.request.*;
import com.prestigeplanner.marketplace.dto.response.MarketplaceStatsResponse;
import com.prestigeplanner.marketplace.entity.*;

import java.util.List;

public interface MarketplaceService {

    List<ServicePackage> getServices(String status, String categoryId, String search, String vendorId, Long minPrice, Long maxPrice);

    List<ServicePackage> getRankedServices(String status, String categoryId, String search, String vendorId, Long minPrice, Long maxPrice);

    ServicePackage getServiceById(String id);

    ServicePackage createService(CreateServiceRequest request, String vendorId, String vendorName, String vendorEmail, String vendorPhone);

    ServicePackage updateService(String id, UpdateServiceRequest request);

    ServicePackage approveService(String id, String adminNote);

    ServicePackage rejectService(String id, String reason);

    ServicePackage requestRevision(String id, String reason);

    List<ServicePackage> bulkApprove(List<String> ids, String adminNote);

    ServicePackage toggleStatus(String id);

    void deleteService(String id);

    MarketplaceStatsResponse getStats();

    ServiceBooking createBooking(CreateBookingRequest request, String organizerId, String organizerName, String organizerEmail, String organizerPhone);

    List<ServiceBooking> getBookings(String organizerId, String vendorId, String eventId, String status);

    ServiceReview createReview(CreateReviewRequest request, String organizerId, String organizerName);

    List<ServiceReview> getServiceReviews(String serviceId);

    List<ServiceReview> getReviews(String serviceId, String vendorId);

    // ==========================================
    // REVERSE MARKETPLACE (RFP SERVICE REQUESTS & PROPOSALS)
    // ==========================================

    ServiceRequest createServiceRequest(CreateServicePostRequest request, String organizerId, String organizerName, String organizerEmail, String organizerPhone);

    List<ServiceRequest> getServiceRequests(String organizerId, String categoryId, String status, String search);

    ServiceRequest getServiceRequestById(String id);

    ServiceRequest updateServiceRequestStatus(String id, String status);

    void deleteServiceRequest(String id, String organizerId);

    ServiceProposal submitProposal(SubmitProposalRequest request, String vendorId, String vendorName, String vendorEmail, String vendorPhone, String vendorAvatar);

    List<ServiceProposal> getServiceProposals(String requestId, String vendorId);

    ServiceProposal acceptProposal(String proposalId, String organizerId);

    ServiceProposal rejectProposal(String proposalId, String organizerId);
}
