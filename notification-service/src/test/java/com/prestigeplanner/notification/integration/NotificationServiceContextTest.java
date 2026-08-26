package com.prestigeplanner.notification.integration;
import com.prestigeplanner.notification.NotificationServiceApplication;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(classes = NotificationServiceApplication.class, webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("test")
class NotificationServiceContextTest {
    @Test
    void contextLoads() { }
}
