package com.prestigeplanner.user.dto.response;
import com.prestigeplanner.user.entity.RoleRevocationRequest;
import java.time.Instant;
import java.util.UUID;
public record RoleRevocationResponse(UUID id, UUID userId, String userEmail, String currentRole, String reason,
        String status, String adminNote, UUID reviewedBy, Instant reviewedAt, Instant createdAt, Instant updatedAt) {
    public static RoleRevocationResponse from(RoleRevocationRequest r, String email) {
        return new RoleRevocationResponse(r.getId(), r.getUserId(), email, r.getCurrentRole(), r.getReason(), r.getStatus(), r.getAdminNote(), r.getReviewedBy(), r.getReviewedAt(), r.getCreatedAt(), r.getUpdatedAt());
    }
}
