package com.prestigeplanner.user.dto.response;

import lombok.AllArgsConstructor;
import lombok.Data;
import java.util.UUID;

@Data @AllArgsConstructor
public class NotificationRecipientResponse {
    private UUID id;
    private String email;
    private String fullName;
    private String role;
}
