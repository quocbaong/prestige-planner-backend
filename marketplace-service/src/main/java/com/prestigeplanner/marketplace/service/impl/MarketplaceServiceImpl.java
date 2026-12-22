package com.prestigeplanner.marketplace.service.impl;

import com.prestigeplanner.marketplace.client.NotificationClient;
import com.prestigeplanner.marketplace.client.EventDirectoryClient;
import com.prestigeplanner.marketplace.client.EventDirectoryClient.EventDetails;
import com.prestigeplanner.marketplace.dto.request.*;
import com.prestigeplanner.marketplace.dto.response.MarketplaceStatsResponse;
import com.prestigeplanner.marketplace.entity.*;
import com.prestigeplanner.marketplace.repository.*;
import com.prestigeplanner.marketplace.service.MarketplaceService;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class MarketplaceServiceImpl implements MarketplaceService {

    private final ServicePackageRepository serviceRepository;
    private final ServiceBookingRepository bookingRepository;
    private final NotificationClient notificationClient;
    private final VendorChatMetricsRepository vendorMetrics;
    private final ServiceReviewRepository reviewRepository;
    private final ServiceRequestRepository requestRepository;
    private final ServiceProposalRepository proposalRepository;
    private final EventDirectoryClient eventDirectoryClient;

    @Override
    @Transactional(readOnly = true)
    public List<ServicePackage> getRankedServices(String status, String categoryId, String search, String vendorId, Long minPrice, Long maxPrice) {
        List<ServicePackage> services = new ArrayList<>(getServices(status, categoryId, search, vendorId, minPrice, maxPrice));
        services.sort(Comparator.comparingDouble((ServicePackage service) -> service.getRankScore() == null ? 0.0 : service.getRankScore())
                .reversed().thenComparing(ServicePackage::getCreatedAt, Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(ServicePackage::getId));
        return services;
    }

    @Override
    @Transactional(readOnly = true)
    public List<ServicePackage> getServices(String status, String categoryId, String search, String vendorId, Long minPrice, Long maxPrice) {
        String cleanStatus = (status == null || status.equalsIgnoreCase("ALL")) ? null : status;
        String cleanCategory = (categoryId == null || categoryId.equalsIgnoreCase("all")) ? null : categoryId;
        String cleanSearch = (search == null || search.trim().isEmpty()) ? null : search.trim().toLowerCase();
        String cleanVendorId = (vendorId == null || vendorId.trim().isEmpty()) ? null : vendorId.trim();

        Specification<ServicePackage> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (cleanStatus != null) {
                predicates.add(cb.equal(root.get("status"), cleanStatus));
            }
            if (cleanCategory != null) {
                predicates.add(cb.equal(root.get("categoryId"), cleanCategory));
            }
            if (cleanVendorId != null) {
                predicates.add(cb.equal(root.get("vendorId"), cleanVendorId));
            }
            if (minPrice != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("price"), minPrice));
            }
            if (maxPrice != null) {
                predicates.add(cb.lessThanOrEqualTo(root.get("price"), maxPrice));
            }
            if (cleanSearch != null) {
                String pattern = "%" + cleanSearch + "%";
                Predicate nameMatch = cb.like(cb.lower(root.get("name")), pattern);
                Predicate vendorMatch = cb.like(cb.lower(root.get("vendorName")), pattern);
                Predicate catMatch = cb.like(cb.lower(root.get("categoryName")), pattern);
                Predicate descMatch = cb.like(cb.lower(root.get("description")), pattern);
                predicates.add(cb.or(nameMatch, vendorMatch, catMatch, descMatch));
            }
            query.orderBy(cb.desc(root.get("createdAt")));
            return cb.and(predicates.toArray(new Predicate[0]));
        };

        List<ServicePackage> services = serviceRepository.findAll(spec);
        populateMetrics(services);
        return services;
    }

    @Override
    @Transactional(readOnly = true)
    public ServicePackage getServiceById(String id) {
        ServicePackage service = serviceRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy gói dịch vụ: " + id));
        populateMetrics(List.of(service));
        return service;
    }

    private void populateMetrics(List<ServicePackage> services) {
        List<String> ids = services.stream().map(ServicePackage::getVendorId).filter(Objects::nonNull).distinct().toList();
        Map<String, VendorChatMetrics> metrics = vendorMetrics.findAllById(ids).stream()
                .collect(Collectors.toMap(VendorChatMetrics::getVendorId, value -> value));
        for (ServicePackage service : services) {
            VendorChatMetrics value = metrics.get(service.getVendorId());
            double rate = value == null ? 100.0 : value.getResponseRate();
            service.setVendorResponseRate(rate);
            service.setVendorAvgResponseMinutes(value == null ? null : value.getAvgResponseMinutes());
            double rating = service.getRating() == null ? 0 : service.getRating();
            int bookings = service.getBookingsCount() == null ? 0 : Math.max(0, service.getBookingsCount());
            double verified = Boolean.TRUE.equals(service.getVendorVerified()) ? 1.0 : 0.0;
            service.setRankScore(0.45 * (rating / 5.0) + 0.25 * (rate / 100.0)
                    + 0.20 * Math.min(1.0, Math.log1p(bookings) / Math.log(51.0)) + 0.10 * verified);
        }
    }

    @Override
    @Transactional
    public ServicePackage createService(CreateServiceRequest request, String vendorId, String vendorName, String vendorEmail, String vendorPhone) {
        long count = serviceRepository.count();
        String newId = String.format("SRV-%03d", count + 1);

        String effectiveVendorId = vendorId;
        String effectiveVendorName = vendorName;
        String effectiveVendorEmail = vendorEmail;
        String effectiveVendorPhone = request.getVendorPhone() != null ? request.getVendorPhone() : vendorPhone;

        ServicePackage entity = ServicePackage.builder()
                .id(newId)
                .name(request.getName())
                .categoryId(request.getCategoryId())
                .categoryName(request.getCategoryName() != null ? request.getCategoryName() : resolveCategoryName(request.getCategoryId()))
                .vendorId(effectiveVendorId)
                .vendorName(effectiveVendorName)
                .vendorPhone(effectiveVendorPhone)
                .vendorEmail(effectiveVendorEmail)
                .vendorAvatar(request.getVendorAvatar() != null ? request.getVendorAvatar() : "https://images.unsplash.com/photo-1534528741775-53994a69daeb?auto=format&fit=crop&w=200&q=80")
                .vendorRating(5.0)
                .vendorVerified(true)
                .price(request.getPrice())
                .priceUnit(request.getPriceUnit() != null ? request.getPriceUnit() : "gói trọn gói")
                .depositRate(request.getDepositRate() != null ? request.getDepositRate() : 30)
                .status(request.getStatus() != null && !request.getStatus().isBlank() ? request.getStatus() : "DRAFT")
                .leadTime(request.getLeadTime() != null ? request.getLeadTime() : "2 giờ trước sự kiện")
                .capacity(request.getCapacity() != null ? request.getCapacity() : "100 - 300 khách")
                .rating(5.0)
                .reviewCount(0)
                .bookingsCount(0)
                .revenue("0M")
                .imageUrl(request.getImageUrl() != null && !request.getImageUrl().trim().isEmpty()
                        ? request.getImageUrl()
                        : "https://images.unsplash.com/photo-1511578314322-379afb476865?auto=format&fit=crop&w=800&q=80")
                .description(request.getDescription() != null ? request.getDescription() : "Dịch vụ chất lượng cao được cung cấp bởi đối tác uy tín của Prestige Planner.")
                .includedItems(request.getIncludedItems() != null ? new ArrayList<>(request.getIncludedItems()) : new ArrayList<>())
                .cancellationPolicy(request.getCancellationPolicy() != null ? request.getCancellationPolicy() : "Hoàn 100% cọc trước 7 ngày, hoàn 50% trước 3 ngày, không hoàn sau 48h.")
                .createdAt(LocalDateTime.now())
                .build();

        log.info("Vendor created new service package: id={}, name={}, status={}", newId, entity.getName(), entity.getStatus());
        ServicePackage saved = serviceRepository.save(entity);
        populateMetrics(List.of(saved));

        if ("PENDING".equalsIgnoreCase(saved.getStatus())) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("serviceId", saved.getId());
            payload.put("serviceName", saved.getName());
            payload.put("vendorId", saved.getVendorId());
            payload.put("vendorName", saved.getVendorName());
            payload.put("categoryName", saved.getCategoryName());
            notificationClient.sendEvent("service.submitted", payload);
        }
        return saved;
    }

    @Override
    @Transactional
    public ServicePackage updateService(String id, UpdateServiceRequest request) {
        ServicePackage existing = getServiceById(id);

        if (request.getName() != null) existing.setName(request.getName());
        if (request.getCategoryId() != null) existing.setCategoryId(request.getCategoryId());
        if (request.getCategoryName() != null) existing.setCategoryName(request.getCategoryName());
        if (request.getPrice() != null) existing.setPrice(request.getPrice());
        if (request.getPriceUnit() != null) existing.setPriceUnit(request.getPriceUnit());
        if (request.getDepositRate() != null) existing.setDepositRate(request.getDepositRate());
        if (request.getLeadTime() != null) existing.setLeadTime(request.getLeadTime());
        if (request.getCapacity() != null) existing.setCapacity(request.getCapacity());
        if (request.getDescription() != null) existing.setDescription(request.getDescription());
        if (request.getImageUrl() != null) existing.setImageUrl(request.getImageUrl());
        if (request.getIncludedItems() != null) existing.setIncludedItems(new ArrayList<>(request.getIncludedItems()));
        if (request.getCancellationPolicy() != null) existing.setCancellationPolicy(request.getCancellationPolicy());
        if (request.getStatus() != null) {
            String oldStatus = existing.getStatus();
            existing.setStatus(request.getStatus());
            if ("PENDING".equalsIgnoreCase(request.getStatus()) && !"PENDING".equalsIgnoreCase(oldStatus)) {
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("serviceId", existing.getId());
                payload.put("serviceName", existing.getName());
                payload.put("vendorId", existing.getVendorId());
                payload.put("vendorName", existing.getVendorName());
                payload.put("categoryName", existing.getCategoryName());
                notificationClient.sendEvent("service.submitted", payload);
            }
        }

        return serviceRepository.save(existing);
    }

    @Override
    @Transactional
    public ServicePackage approveService(String id, String adminNote) {
        ServicePackage existing = getServiceById(id);
        existing.setStatus("ACTIVE");
        existing.setApprovedAt(LocalDateTime.now());
        existing.setAdminNote(adminNote != null && !adminNote.trim().isEmpty() ? adminNote : "Đã kiểm duyệt đạt tiêu chuẩn sàn Prestige Planner.");
        existing.setRevisionReason(null);
        existing.setRejectionReason(null);
        log.info("Admin approved service: id={}, note={}", id, adminNote);
        ServicePackage saved = serviceRepository.save(existing);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("serviceId", saved.getId());
        payload.put("serviceName", saved.getName());
        payload.put("vendorId", saved.getVendorId());
        payload.put("adminNote", saved.getAdminNote());
        notificationClient.sendEvent("service.approved", payload);

        return saved;
    }

    @Override
    @Transactional
    public ServicePackage rejectService(String id, String reason) {
        ServicePackage existing = getServiceById(id);
        existing.setStatus("REJECTED");
        existing.setRejectionReason(reason != null && !reason.trim().isEmpty() ? reason : "Dịch vụ không đáp ứng tiêu chuẩn của sàn.");
        log.info("Admin rejected service: id={}, reason={}", id, reason);
        ServicePackage saved = serviceRepository.save(existing);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("serviceId", saved.getId());
        payload.put("serviceName", saved.getName());
        payload.put("vendorId", saved.getVendorId());
        payload.put("reason", saved.getRejectionReason());
        notificationClient.sendEvent("service.rejected", payload);

        return saved;
    }

    @Override
    @Transactional
    public ServicePackage requestRevision(String id, String reason) {
        ServicePackage existing = getServiceById(id);
        existing.setStatus("REVISION");
        existing.setRevisionReason(reason != null && !reason.trim().isEmpty() ? reason : "Vui lòng bổ sung thêm thông số kỹ thuật và giấy tờ kiểm định.");
        log.info("Admin requested revision for service: id={}, reason={}", id, reason);
        ServicePackage saved = serviceRepository.save(existing);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("serviceId", saved.getId());
        payload.put("serviceName", saved.getName());
        payload.put("vendorId", saved.getVendorId());
        payload.put("reason", saved.getRevisionReason());
        notificationClient.sendEvent("service.revision", payload);

        return saved;
    }

    @Override
    @Transactional
    public List<ServicePackage> bulkApprove(List<String> ids, String adminNote) {
        List<ServicePackage> approved = new ArrayList<>();
        String note = adminNote != null ? adminNote : "Đã duyệt hàng loạt bởi Admin.";
        for (String id : ids) {
            serviceRepository.findById(id).ifPresent(s -> {
                s.setStatus("ACTIVE");
                s.setApprovedAt(LocalDateTime.now());
                s.setAdminNote(note);
                s.setRevisionReason(null);
                s.setRejectionReason(null);
                ServicePackage saved = serviceRepository.save(s);
                approved.add(saved);

                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("serviceId", saved.getId());
                payload.put("serviceName", saved.getName());
                payload.put("vendorId", saved.getVendorId());
                payload.put("adminNote", saved.getAdminNote());
                notificationClient.sendEvent("service.approved", payload);
            });
        }
        return approved;
    }

    @Override
    @Transactional
    public ServicePackage toggleStatus(String id) {
        ServicePackage existing = getServiceById(id);
        if ("ACTIVE".equalsIgnoreCase(existing.getStatus())) {
            existing.setStatus("PAUSED");
        } else if ("PAUSED".equalsIgnoreCase(existing.getStatus())) {
            existing.setStatus("ACTIVE");
        }
        return serviceRepository.save(existing);
    }

    @Override
    @Transactional
    public void deleteService(String id) {
        serviceRepository.deleteById(id);
        log.info("Deleted service package: id={}", id);
    }

    @Override
    @Transactional(readOnly = true)
    public MarketplaceStatsResponse getStats() {
        long total = serviceRepository.count();
        long pending = serviceRepository.countByStatus("PENDING");
        long active = serviceRepository.countByStatus("ACTIVE");
        long paused = serviceRepository.countByStatus("PAUSED");
        long revision = serviceRepository.countByStatus("REVISION");
        long rejected = serviceRepository.countByStatus("REJECTED");
        long totalBookings = bookingRepository.count();

        return MarketplaceStatsResponse.builder()
                .total(total)
                .pending(pending)
                .active(active)
                .paused(paused)
                .revision(revision)
                .rejected(rejected)
                .totalBookings(totalBookings)
                .build();
    }

    @Override
    @Transactional
    public ServiceBooking createBooking(CreateBookingRequest request, String organizerId, String organizerName, String organizerEmail, String organizerPhone) {
        EventDetails event = requireOwnEvent(request.getEventId(), organizerId);
        long count = bookingRepository.count();
        String bookingId = String.format("BKG-2026-%03d", count + 1);

        ServicePackage service = serviceRepository.findById(request.getServiceId())
                .orElseThrow(() -> new IllegalArgumentException("Service not found"));
        if (!"ACTIVE".equals(service.getStatus()) || service.getVendorId() == null || service.getVendorId().isBlank()) {
            throw new IllegalArgumentException("Service is not available for booking");
        }
        String serviceName = request.getServiceName() != null ? request.getServiceName() : (service != null ? service.getName() : "Dịch vụ sự kiện");
        String vendorId = service.getVendorId();
        String vendorName = service.getVendorName();
        String vendorPhone = service.getVendorPhone();
        String vendorEmail = service.getVendorEmail();

        long price = service.getPrice();
        long deposit = Math.round(price * (service.getDepositRate() / 100.0));

        Instant effectiveStart = request.getServiceStartAt() != null ? request.getServiceStartAt() : event.startDate();
        Instant effectiveEnd = request.getServiceEndAt() != null ? request.getServiceEndAt() : event.endDate();
        if (effectiveStart == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Thiếu thời gian bắt đầu thực hiện dịch vụ");
        }
        if (effectiveEnd != null && !effectiveEnd.isAfter(effectiveStart)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Thời gian kết thúc dịch vụ phải sau thời gian bắt đầu");
        }
        validateLeadTime(effectiveStart, service.getLeadTime());

        ServiceBooking booking = ServiceBooking.builder()
                .id(bookingId)
                .serviceId(request.getServiceId())
                .serviceName(serviceName)
                .vendorId(vendorId)
                .vendorName(vendorName)
                .vendorPhone(vendorPhone)
                .vendorEmail(vendorEmail)
                .organizerId(organizerId)
                .organizerName(organizerName)
                .organizerPhone(request.getOrganizerPhone() != null ? request.getOrganizerPhone() : organizerPhone)
                .organizerEmail(request.getOrganizerEmail() != null ? request.getOrganizerEmail() : organizerEmail)
                .eventId(event.eventId())
                .eventName(event.title())
                .eventDate(effectiveStart.toString())
                .eventLocation(eventLocation(event))
                .eventStartAt(effectiveStart)
                .eventEndAt(effectiveEnd)
                .quotedPrice(price)
                .depositAmount(deposit)
                .status("REQUESTED")
                .surveyStatus("PENDING")
                .contractStatus("DRAFT")
                .notes(request.getNotes())
                .createdAt(LocalDateTime.now())
                .build();

        // Increment bookings count on service
        if (service != null) {
            service.setBookingsCount(service.getBookingsCount() + 1);
            serviceRepository.save(service);
        }

        log.info("Organizer created service booking request: bookingId={}, serviceId={}", bookingId, request.getServiceId());
        return bookingRepository.save(booking);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ServiceBooking> getBookings(String organizerId, String vendorId, String eventId, String status) {
        if (organizerId != null && !organizerId.trim().isEmpty()) {
            if (eventId != null) {
                EventDetails event = requireOwnEvent(eventId, organizerId);
                return bookingRepository.findByOrganizerIdAndEventIdOrderByCreatedAtDesc(organizerId, event.eventId());
            }
            return bookingRepository.findByOrganizerIdOrderByCreatedAtDesc(organizerId);
        }
        if (vendorId != null && !vendorId.trim().isEmpty()) {
            return bookingRepository.findByVendorIdOrderByCreatedAtDesc(vendorId);
        }
        if (eventId != null && !eventId.trim().isEmpty()) {
            return bookingRepository.findByEventIdOrderByCreatedAtDesc(eventId);
        }
        if (status != null && !status.trim().isEmpty() && !status.equalsIgnoreCase("ALL")) {
            return bookingRepository.findByStatusOrderByCreatedAtDesc(status);
        }
        return bookingRepository.findAllByOrderByCreatedAtDesc();
    }

    @Override
    @Transactional
    public ServiceReview createReview(CreateReviewRequest request, String organizerId, String organizerName) {
        String reviewId = "REV-" + System.currentTimeMillis();

        ServiceBooking booking = bookingRepository.findById(request.getBookingId()).orElse(null);
        ServicePackage service = serviceRepository.findById(request.getServiceId()).orElse(null);

        String sName = (service != null && service.getName() != null) ? service.getName() : request.getServiceName();
        String vId = (service != null && service.getVendorId() != null) ? service.getVendorId() : request.getVendorId();
        String vName = (service != null && service.getVendorName() != null) ? service.getVendorName() : request.getVendorName();
        String oName = (organizerName != null && !organizerName.isBlank()) ? organizerName :
                (booking != null && booking.getOrganizerName() != null ? booking.getOrganizerName() :
                (request.getOrganizerName() != null ? request.getOrganizerName() : "Organizer"));
        String oId = (organizerId != null && !organizerId.isBlank()) ? organizerId :
                (booking != null && booking.getOrganizerId() != null ? booking.getOrganizerId() :
                (request.getOrganizerId() != null ? request.getOrganizerId() : "anonymous"));

        ServiceReview review = ServiceReview.builder()
                .id(reviewId)
                .bookingId(request.getBookingId())
                .serviceId(request.getServiceId())
                .serviceName(sName)
                .vendorId(vId)
                .vendorName(vName)
                .organizerId(oId)
                .organizerName(oName)
                .rating(request.getRating())
                .tags(request.getTags())
                .comment(request.getComment())
                .createdAt(LocalDateTime.now())
                .build();

        review = reviewRepository.save(review);

        // Recalculate and update ServicePackage rating & reviewCount
        if (service != null) {
            List<ServiceReview> allReviews = reviewRepository.findByServiceIdOrderByCreatedAtDesc(request.getServiceId());
            double avgRating = allReviews.stream().mapToInt(ServiceReview::getRating).average().orElse(5.0);
            service.setRating(Math.round(avgRating * 10.0) / 10.0);
            service.setReviewCount(allReviews.size());
            serviceRepository.save(service);
            log.info("Updated service package after review: serviceId={}, newRating={}, totalReviews={}",
                    service.getId(), service.getRating(), service.getReviewCount());
        }

        return review;
    }

    @Override
    @Transactional(readOnly = true)
    public List<ServiceReview> getServiceReviews(String serviceId) {
        return reviewRepository.findByServiceIdOrderByCreatedAtDesc(serviceId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ServiceReview> getReviews(String serviceId, String vendorId) {
        if (serviceId != null && !serviceId.isBlank()) {
            return reviewRepository.findByServiceIdOrderByCreatedAtDesc(serviceId);
        }
        if (vendorId != null && !vendorId.isBlank()) {
            return reviewRepository.findByVendorIdOrderByCreatedAtDesc(vendorId);
        }
        return reviewRepository.findAll();
    }

    // ==========================================
    // REVERSE MARKETPLACE (RFP SERVICE REQUESTS & PROPOSALS)
    // ==========================================

    @Override
    @Transactional
    public ServiceRequest createServiceRequest(CreateServicePostRequest request, String organizerId, String organizerName, String organizerEmail, String organizerPhone) {
        Long budget = request.getBudget();
        if (budget == null || budget < 100_000 || budget % 100_000 != 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Ngân sách phải là bội số của 100.000đ và tối thiểu 100.000đ");
        }
        String requestId = "REQ-" + System.currentTimeMillis();
        String catName = request.getCategoryName() != null && !request.getCategoryName().isBlank()
                ? request.getCategoryName()
                : resolveCategoryName(request.getCategoryId());

        ServiceRequest entity = ServiceRequest.builder()
                .id(requestId)
                .title(request.getTitle())
                .categoryId(request.getCategoryId())
                .categoryName(catName)
                .organizerId(organizerId)
                .organizerName(organizerName)
                .organizerEmail(organizerEmail)
                .organizerPhone(organizerPhone != null ? organizerPhone : request.getOrganizerPhone())
                .organizerAvatar(request.getOrganizerAvatar())
                .eventId(request.getEventId())
                .eventName(request.getEventName())
                .eventDate(request.getEventDate())
                .eventLocation(request.getEventLocation())
                .budget(request.getBudget())
                .expectedAttendees(request.getExpectedAttendees())
                .description(request.getDescription())
                .requiredItems(request.getRequiredItems() != null ? request.getRequiredItems() : new ArrayList<>())
                .deadline(request.getDeadline())
                .status("OPEN")
                .proposalsCount(0)
                .createdAt(LocalDateTime.now())
                .updatedAt(LocalDateTime.now())
                .build();

        log.info("Creating ServiceRequest: id={}, title={}, organizerId={}", requestId, request.getTitle(), organizerId);
        return requestRepository.save(entity);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ServiceRequest> getServiceRequests(String organizerId, String categoryId, String status, String search) {
        List<ServiceRequest> list = requestRepository.findAllByOrderByCreatedAtDesc();
        return list.stream()
                .filter(req -> organizerId == null || organizerId.isBlank() || organizerId.equals(req.getOrganizerId()))
                .filter(req -> categoryId == null || categoryId.isBlank() || "all".equalsIgnoreCase(categoryId) || categoryId.equals(req.getCategoryId()))
                .filter(req -> status == null || status.isBlank() || "ALL".equalsIgnoreCase(status) || status.equalsIgnoreCase(req.getStatus()))
                .filter(req -> {
                    if (search == null || search.trim().isEmpty()) return true;
                    String q = search.trim().toLowerCase();
                    boolean matchTitle = req.getTitle() != null && req.getTitle().toLowerCase().contains(q);
                    boolean matchEvent = req.getEventName() != null && req.getEventName().toLowerCase().contains(q);
                    boolean matchOrg = req.getOrganizerName() != null && req.getOrganizerName().toLowerCase().contains(q);
                    boolean matchDesc = req.getDescription() != null && req.getDescription().toLowerCase().contains(q);
                    return matchTitle || matchEvent || matchOrg || matchDesc;
                })
                .collect(Collectors.toList());
    }

    @Override
    @Transactional(readOnly = true)
    public ServiceRequest getServiceRequestById(String id) {
        return requestRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy yêu cầu dịch vụ với mã: " + id));
    }

    @Override
    @Transactional
    public ServiceRequest updateServiceRequestStatus(String id, String status) {
        ServiceRequest req = getServiceRequestById(id);
        req.setStatus(status.toUpperCase());
        req.setUpdatedAt(LocalDateTime.now());
        return requestRepository.save(req);
    }

    @Override
    @Transactional
    public void deleteServiceRequest(String id, String organizerId) {
        ServiceRequest req = getServiceRequestById(id);
        if (!req.getOrganizerId().equals(organizerId)) {
            throw new IllegalArgumentException("Chỉ người tạo mới có quyền xóa bài đăng này");
        }
        requestRepository.delete(req);
    }

    @Override
    @Transactional
    public ServiceProposal submitProposal(SubmitProposalRequest request, String vendorId, String vendorName, String vendorEmail, String vendorPhone, String vendorAvatar) {
        ServiceRequest serviceRequest = getServiceRequestById(request.getRequestId());
        if (!"OPEN".equalsIgnoreCase(serviceRequest.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Bài đăng này đã chốt đối tác và dừng nhận báo giá");
        }

        Long budget = serviceRequest.getBudget();
        if (budget != null && request.getProposedPrice() < budget) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Giá chào thầu phải bằng hoặc cao hơn ngân sách dự kiến của nhà tổ chức");
        }

        String proposalId = "PROP-" + System.currentTimeMillis();
        long deposit = request.getDepositAmount() != null
                ? request.getDepositAmount()
                : Math.round(request.getProposedPrice() * 0.3);

        ServiceProposal proposal = ServiceProposal.builder()
                .id(proposalId)
                .requestId(request.getRequestId())
                .vendorId(vendorId)
                .vendorName(vendorName)
                .vendorPhone(vendorPhone != null ? vendorPhone : request.getVendorPhone())
                .vendorEmail(vendorEmail != null ? vendorEmail : request.getVendorEmail())
                .vendorAvatar(vendorAvatar != null ? vendorAvatar : request.getVendorAvatar())
                .vendorRating(5.0)
                .proposedPrice(request.getProposedPrice())
                .depositAmount(deposit)
                .scopeOfWork(request.getScopeOfWork())
                .serviceId(request.getServiceId())
                .notes(request.getNotes())
                .status("PENDING")
                .createdAt(LocalDateTime.now())
                .build();

        ServiceProposal saved = proposalRepository.save(proposal);

        // Update proposalsCount on ServiceRequest
        int count = proposalRepository.countByRequestId(serviceRequest.getId());
        serviceRequest.setProposalsCount(count);
        serviceRequest.setUpdatedAt(LocalDateTime.now());
        requestRepository.save(serviceRequest);

        log.info("Submitted proposal: id={}, requestId={}, vendorId={}, price={}", proposalId, request.getRequestId(), vendorId, request.getProposedPrice());
        return saved;
    }

    @Override
    @Transactional(readOnly = true)
    public List<ServiceProposal> getServiceProposals(String requestId, String vendorId) {
        if (requestId != null && !requestId.isBlank()) {
            return proposalRepository.findByRequestIdOrderByCreatedAtDesc(requestId);
        }
        if (vendorId != null && !vendorId.isBlank()) {
            return proposalRepository.findByVendorIdOrderByCreatedAtDesc(vendorId);
        }
        return proposalRepository.findAll();
    }

    @Override
    @Transactional
    public ServiceProposal acceptProposal(String proposalId, String organizerId) {
        ServiceProposal proposal = proposalRepository.findById(proposalId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy đề xuất báo giá với mã: " + proposalId));

        ServiceRequest serviceRequest = getServiceRequestById(proposal.getRequestId());
        if (!serviceRequest.getOrganizerId().equals(organizerId)) {
            throw new IllegalArgumentException("Chỉ người tạo bài đăng mới có quyền chấp nhận báo giá này");
        }
        if (!"OPEN".equalsIgnoreCase(serviceRequest.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Bài đăng này đã chốt đối tác và dừng nhận báo giá");
        }
        if (!"PENDING".equalsIgnoreCase(proposal.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Báo giá này không còn ở trạng thái chờ duyệt");
        }

        EventDetails event = requireOwnEvent(serviceRequest.getEventId(), organizerId);
        Long deposit = proposal.getDepositAmount();
        if (deposit == null) {
            ServicePackage service = serviceRepository.findById(proposal.getServiceId() == null ? "" : proposal.getServiceId())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "Không tìm thấy gói dịch vụ để tính tiền cọc"));
            deposit = Math.round(proposal.getProposedPrice() * (service.getDepositRate() / 100.0));
        }

        // 1. Mark accepted proposal
        proposal.setStatus("ACCEPTED");
        ServiceProposal accepted = proposalRepository.save(proposal);

        // 2. Mark other proposals as REJECTED
        List<ServiceProposal> allProposals = proposalRepository.findByRequestIdOrderByCreatedAtDesc(serviceRequest.getId());
        for (ServiceProposal p : allProposals) {
            if (!p.getId().equals(proposal.getId()) && "PENDING".equalsIgnoreCase(p.getStatus())) {
                p.setStatus("REJECTED");
                proposalRepository.save(p);
            }
        }

        // 3. Mark request as FULFILLED
        serviceRequest.setStatus("FULFILLED");
        serviceRequest.setUpdatedAt(LocalDateTime.now());
        requestRepository.save(serviceRequest);

        // 4. Automatically create ServiceBooking
        String bookingId = "SB-" + System.currentTimeMillis();
        String effectiveServiceId = proposal.getServiceId() != null && !proposal.getServiceId().isBlank()
                ? proposal.getServiceId()
                : "CUSTOM-" + serviceRequest.getId();

        ServiceBooking booking = ServiceBooking.builder()
                .id(bookingId)
                .serviceId(effectiveServiceId)
                .serviceName(serviceRequest.getTitle())
                .vendorId(proposal.getVendorId())
                .vendorName(proposal.getVendorName())
                .vendorPhone(proposal.getVendorPhone())
                .vendorEmail(proposal.getVendorEmail())
                .organizerId(serviceRequest.getOrganizerId())
                .organizerName(serviceRequest.getOrganizerName())
                .organizerPhone(serviceRequest.getOrganizerPhone())
                .organizerEmail(serviceRequest.getOrganizerEmail())
                .eventId(event.eventId())
                .eventName(event.title())
                .eventDate(event.startDate().toString())
                .eventLocation(eventLocation(event))
                .eventStartAt(event.startDate())
                .eventEndAt(event.endDate())
                .quotedPrice(proposal.getProposedPrice())
                .depositAmount(deposit)
                .status("REQUESTED")
                .surveyStatus("PENDING")
                .contractStatus("DRAFT")
                .notes("Đã chốt từ đề xuất đấu thầu #" + proposal.getId() + ": " + proposal.getScopeOfWork())
                .createdAt(LocalDateTime.now())
                .build();

        bookingRepository.save(booking);
        log.info("Accepted proposal {} and created booking {}", proposalId, bookingId);

        return accepted;
    }

    @Override
    @Transactional
    public ServiceProposal rejectProposal(String proposalId, String organizerId) {
        ServiceProposal proposal = proposalRepository.findById(proposalId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy đề xuất báo giá"));

        ServiceRequest serviceRequest = getServiceRequestById(proposal.getRequestId());
        if (!serviceRequest.getOrganizerId().equals(organizerId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Chỉ người tạo bài đăng mới có quyền từ chối báo giá này");
        }
        if (!"OPEN".equalsIgnoreCase(serviceRequest.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Bài đăng này đã chốt đối tác và dừng nhận báo giá");
        }
        if (!"PENDING".equalsIgnoreCase(proposal.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Báo giá này không còn ở trạng thái chờ duyệt");
        }

        proposal.setStatus("REJECTED");
        ServiceProposal saved = proposalRepository.save(proposal);
        log.info("Rejected proposal {} by organizer {}", proposalId, organizerId);
        return saved;
    }

    private void validateLeadTime(Instant serviceStartAt, String leadTimeStr) {
        long leadMinutes = parseLeadTimeMinutes(leadTimeStr);
        Instant requiredSetupAt = serviceStartAt.minus(leadMinutes, ChronoUnit.MINUTES);
        Instant now = Instant.now();
        if (!requiredSetupAt.isAfter(now)) {
            Instant earliestValidStart = now.plus(leadMinutes, ChronoUnit.MINUTES);
            DateTimeFormatter fmt = DateTimeFormatter.ofPattern("HH:mm, 'ngày' dd/MM/yyyy")
                    .withZone(ZoneId.of("Asia/Ho_Chi_Minh"));
            String label = formatLeadTimeLabel(leadMinutes);
            String msg = !serviceStartAt.isAfter(now)
                    ? String.format("Thời gian bắt đầu dịch vụ đã qua! Cần đặt trước tối thiểu %s — thời gian bắt đầu sớm nhất có thể đặt là %s.", label, fmt.format(earliestValidStart))
                    : String.format("Không đủ thời gian chuẩn bị (%s trước giờ G)! Thời gian bắt đầu sớm nhất có thể đặt là %s.", label, fmt.format(earliestValidStart));
            throw new ResponseStatusException(HttpStatus.CONFLICT, msg);
        }
    }

    private long parseLeadTimeMinutes(String leadTimeStr) {
        if (leadTimeStr == null || leadTimeStr.isBlank()) return 120L;
        String trimmed = leadTimeStr.trim().toLowerCase(Locale.ROOT);
        Matcher minuteMatcher = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*(?:phút|mins?|minutes?)").matcher(trimmed);
        if (minuteMatcher.find()) {
            return Math.max(1L, Math.round(Double.parseDouble(minuteMatcher.group(1))));
        }
        Matcher dayMatcher = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*(?:ngày|days?)").matcher(trimmed);
        if (dayMatcher.find()) {
            return Math.max(1L, Math.round(Double.parseDouble(dayMatcher.group(1)) * 24 * 60));
        }
        Matcher hourMatcher = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*(?:giờ|tiếng|h|hours?)").matcher(trimmed);
        if (hourMatcher.find()) {
            return Math.max(1L, Math.round(Double.parseDouble(hourMatcher.group(1)) * 60));
        }
        Matcher numOnly = Pattern.compile("^(\\d+(?:\\.\\d+)?)$").matcher(trimmed);
        if (numOnly.find()) {
            return Math.max(1L, Math.round(Double.parseDouble(numOnly.group(1)) * 60));
        }
        return 120L;
    }

    private String formatLeadTimeLabel(long leadMinutes) {
        if (leadMinutes < 60) return leadMinutes + " phút";
        if (leadMinutes % (24 * 60) == 0) return (leadMinutes / (24 * 60)) + " ngày";
        if (leadMinutes % 60 == 0) return (leadMinutes / 60) + " giờ";
        return String.format(Locale.ROOT, "%.1f giờ", leadMinutes / 60.0);
    }

    private EventDetails requireOwnEvent(String eventId, String organizerId) {
        try {
            if (eventId == null || !UUID.fromString(eventId).toString().equalsIgnoreCase(eventId)) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Vui lòng chọn sự kiện của bạn");
        }
        EventDetails event = eventDirectoryClient.getEvent(eventId);
        if (!eventId.equalsIgnoreCase(event.eventId()) || !Objects.equals(organizerId, event.organizerId())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Vui lòng chọn sự kiện của bạn");
        }
        return event;
    }

    private String eventLocation(EventDetails event) {
        return Stream.of(event.venue(), event.address(), event.city())
                .filter(value -> value != null && !value.isBlank())
                .map(String::trim).collect(Collectors.joining(", "));
    }

    private String resolveCategoryName(String categoryId) {
        if (categoryId == null) return "Dịch vụ sự kiện";
        return switch (categoryId) {
            case "sound_light" -> "Âm thanh & Ánh sáng";
            case "stage_decor" -> "Sân khấu & Trang trí";
            case "mc_host" -> "MC & Hoạt náo";
            case "media_photo" -> "Quay phim & Chụp ảnh";
            case "catering" -> "Tiệc & Ẩm thực";
            case "equipment" -> "Màn hình LED & Thiết bị";
            default -> "Dịch vụ sự kiện";
        };
    }
}
