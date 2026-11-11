package com.prestigeplanner.marketplace.service;

import com.prestigeplanner.marketplace.dto.request.CreateBookingRequest;
import com.prestigeplanner.marketplace.dto.request.CreateReviewRequest;
import com.prestigeplanner.marketplace.dto.request.CreateServiceRequest;
import com.prestigeplanner.marketplace.dto.request.UpdateServiceRequest;
import com.prestigeplanner.marketplace.dto.response.MarketplaceStatsResponse;
import com.prestigeplanner.marketplace.entity.ServiceBooking;
import com.prestigeplanner.marketplace.entity.ServicePackage;
import com.prestigeplanner.marketplace.entity.ServiceReview;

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

}
