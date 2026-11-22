package com.prestigeplanner.user.dto.response;

import com.prestigeplanner.user.entity.UpgradeRequest;
import java.time.Instant;
import java.util.UUID;

public record UpgradeRequestResponse(UUID id, String targetRole, String entityType, String status, String legalName,
        String taxCode, String representativeName, String phone, String address, String portfolioUrl, String capability,
        String bankName, String bankAccountNumber, String bankAccountName, String documentName,
        String documentContentType, long documentSize, String adminNote, Instant reviewedAt, Instant withdrawnAt,
        Instant createdAt, Instant updatedAt) {
    public static UpgradeRequestResponse from(UpgradeRequest r) {
        return new UpgradeRequestResponse(r.getId(), r.getTargetRole(), r.getEntityType(), r.getStatus(), r.getLegalName(),
            r.getTaxCode(), r.getRepresentativeName(), r.getPhone(), r.getAddress(), r.getPortfolioUrl(), r.getCapability(),
            r.getBankName(), r.getBankAccountNumber(), r.getBankAccountName(), r.getDocumentName(), r.getDocumentContentType(),
            r.getDocumentSize(), r.getAdminNote(), r.getReviewedAt(), r.getWithdrawnAt(), r.getCreatedAt(), r.getUpdatedAt());
    }
}
