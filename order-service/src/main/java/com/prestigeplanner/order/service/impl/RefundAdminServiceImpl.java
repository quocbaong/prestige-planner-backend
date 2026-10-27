package com.prestigeplanner.order.service.impl;

import com.prestigeplanner.order.dto.response.RefundRequestResponse;
import com.prestigeplanner.order.entity.RefundRequest;
import com.prestigeplanner.order.entity.Registration;
import com.prestigeplanner.order.repository.RefundRequestRepository;
import com.prestigeplanner.order.repository.RegistrationRepository;
import com.prestigeplanner.order.service.RefundAdminService;

import lombok.RequiredArgsConstructor;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@ConditionalOnProperty(name = "prestigeplanner.order.persistence-enabled", havingValue = "true")
@RequiredArgsConstructor
public class RefundAdminServiceImpl implements RefundAdminService {
    private static final Set<String> FILTERS = Set.of("REQUIRED", "RESOLVED", "ALL");

    private final RefundRequestRepository refunds;
    private final RegistrationRepository registrations;

    @Override
    @Transactional(readOnly = true)
    public List<RefundRequestResponse> queue(String status) {
        String filter = status == null || status.isBlank()
                ? "REQUIRED"
                : status.trim().toUpperCase(Locale.ROOT);
        if (!FILTERS.contains(filter)) {
            throw new IllegalArgumentException("Refund status must be REQUIRED, RESOLVED or ALL");
        }

        List<RefundRequest> rows = "ALL".equals(filter)
                ? refunds.findAllByOrderByCreatedAtAsc()
                : refunds.findByStatusOrderByCreatedAtAsc(filter);
        if (rows.isEmpty()) return List.of();

        Map<UUID, Registration> byId = registrations.findAllById(
                        rows.stream().map(RefundRequest::getRegistrationId).collect(Collectors.toSet()))
                .stream()
                .collect(Collectors.toMap(Registration::getId, Function.identity()));
        return rows.stream()
                .map(row -> response(row, byId.get(row.getRegistrationId())))
                .toList();
    }

    @Override
    @Transactional
    public RefundRequestResponse resolve(UUID id, UUID resolvedBy, String note) {
        String cleanNote = note == null || note.isBlank() ? null : note.trim();
        int changed = refunds.resolveIfRequired(id, resolvedBy, cleanNote);
        RefundRequest row = refunds.findById(id).orElseThrow(
                () -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Refund request not found"));
        if (changed == 0 && "RESOLVED".equals(row.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Refund request is already resolved");
        }
        return response(row, registrations.findById(row.getRegistrationId()).orElse(null));
    }

    private static RefundRequestResponse response(RefundRequest row, Registration registration) {
        return RefundRequestResponse.builder()
                .id(row.getId())
                .registrationId(row.getRegistrationId())
                .eventId(registration == null ? null : registration.getEventId())
                .attendeeId(registration == null ? null : registration.getAttendeeId())
                .attendeeName(registration == null ? null : registration.getAttendeeName())
                .attendeeEmail(registration == null ? null : registration.getAttendeeEmail())
                .registrationStatus(registration == null ? null : registration.getStatus())
                .amount(row.getAmount())
                .reason(row.getReason())
                .status(row.getStatus())
                .createdAt(row.getCreatedAt())
                .resolvedAt(row.getResolvedAt())
                .resolvedBy(row.getResolvedBy())
                .resolutionNote(row.getResolutionNote())
                .build();
    }
}
