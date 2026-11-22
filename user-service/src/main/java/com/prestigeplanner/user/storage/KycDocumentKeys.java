package com.prestigeplanner.user.storage;

import java.util.UUID;

public final class KycDocumentKeys {
    private KycDocumentKeys() {}

    public static String create(UUID userId, UUID requestId, String contentType) {
        String extension = switch (contentType) {
            case "application/pdf" -> "pdf";
            case "image/jpeg" -> "jpg";
            case "image/png" -> "png";
            default -> throw new IllegalArgumentException("\u0110\u1ecbnh d\u1ea1ng t\u00e0i li\u1ec7u kh\u00f4ng \u0111\u01b0\u1ee3c h\u1ed7 tr\u1ee3");
        };
        return "kyc/" + userId + "/" + requestId + "/" + UUID.randomUUID() + "." + extension;
    }
}
