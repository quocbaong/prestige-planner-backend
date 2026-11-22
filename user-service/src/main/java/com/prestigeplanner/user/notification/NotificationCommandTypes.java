package com.prestigeplanner.user.notification;

public final class NotificationCommandTypes {
    public static final String UPGRADE_SUBMITTED = "upgrade.submitted";
    public static final String UPGRADE_UPDATED = "upgrade.updated";
    public static final String UPGRADE_WITHDRAWN = "upgrade.withdrawn";
    public static final String UPGRADE_APPROVED = "upgrade.approved";
    public static final String UPGRADE_REJECTED = "upgrade.rejected";
    public static final String REVOCATION_SUBMITTED = "role-revocation.submitted";
    public static final String REVOCATION_WITHDRAWN = "role-revocation.withdrawn";
    public static final String REVOCATION_APPROVED = "role-revocation.approved";
    public static final String REVOCATION_REJECTED = "role-revocation.rejected";

    private NotificationCommandTypes() {}

    public static boolean notifyApplicant(String type) {
        return switch (type) {
            case UPGRADE_SUBMITTED, REVOCATION_SUBMITTED, UPGRADE_APPROVED, UPGRADE_REJECTED,
                    REVOCATION_APPROVED, REVOCATION_REJECTED -> true;
            case UPGRADE_UPDATED, UPGRADE_WITHDRAWN, REVOCATION_WITHDRAWN -> false;
            default -> throw new IllegalArgumentException("Unknown notification type: " + type);
        };
    }

    public static boolean notifyAdmins(String type) {
        return switch (type) {
            case UPGRADE_SUBMITTED, REVOCATION_SUBMITTED, UPGRADE_UPDATED, UPGRADE_WITHDRAWN,
                    REVOCATION_WITHDRAWN -> true;
            case UPGRADE_APPROVED, UPGRADE_REJECTED, REVOCATION_APPROVED, REVOCATION_REJECTED -> false;
            default -> throw new IllegalArgumentException("Unknown notification type: " + type);
        };
    }
}
