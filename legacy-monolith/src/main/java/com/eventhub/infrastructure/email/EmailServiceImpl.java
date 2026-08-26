package com.eventhub.infrastructure.email;

import com.eventhub.infrastructure.notification.NotificationServiceClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import java.util.Map;
import java.util.UUID;
import java.util.Base64;
import java.util.HashMap;

@Slf4j
@Service
@RequiredArgsConstructor
public class EmailServiceImpl implements EmailService {

    private final NotificationServiceClient notificationService;

    @Override
    @Async
    public void sendSimpleMessage(String to, String subject, String text) {
        try {
            notificationService.email("raw-email:" + UUID.randomUUID(), to, subject, "raw-html", Map.of("body", text));
        } catch (Exception e) {
            log.error("Failed to send simple email to {}: {}", to, e.getMessage());
        }
    }

    @Override
    @Async
    public void sendHtmlMessage(String to, String subject, String html) {
        try {
            if (html != null && html.startsWith("notification-template:")) {
                String[] parts = html.split(":", 3);
                notificationService.email("legacy-template:" + UUID.randomUUID(), to, subject, parts[1], decode(parts[2], parts[1]));
            } else {
                notificationService.email("raw-email:" + UUID.randomUUID(), to, subject, "raw-html", Map.of("body", html));
            }
        } catch (Exception e) {
            log.error("Failed to send HTML email to {}: {}", to, e.getMessage());
        }
    }

    private Map<String, Object> decode(String encoded, String template) {
        String[] values = encoded.split("\\.", -1);
        Map<String, Object> variables = new HashMap<>();
        if ("otp-verification".equals(template) && values.length >= 4) {
            variables.put("title", value(values[0]));
            variables.put("message", value(values[1]));
            variables.put("otp", value(values[2]));
            variables.put("expiryMinutes", value(values[3]));
        } else if ("invitation".equals(template) && values.length >= 2) {
            variables.put("eventTitle", value(values[0]));
            variables.put("inviteLink", value(values[1]));
        }
        return variables;
    }

    private String value(String encoded) {
        return new String(Base64.getUrlDecoder().decode(encoded), java.nio.charset.StandardCharsets.UTF_8);
    }
}
