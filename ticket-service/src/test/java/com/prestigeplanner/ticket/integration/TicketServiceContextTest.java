package com.prestigeplanner.ticket.integration;

import com.prestigeplanner.ticket.TicketServiceApplication;
import com.prestigeplanner.ticket.client.*;
import com.prestigeplanner.ticket.config.*;
import com.prestigeplanner.ticket.dto.request.*;
import com.prestigeplanner.ticket.dto.response.*;
import com.prestigeplanner.ticket.qr.*;
import com.prestigeplanner.ticket.service.*;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@org.springframework.test.context.TestPropertySource(properties = "prestigeplanner.ticket.qr.secret=test-only-qr-secret-at-least-32-characters")
@SpringBootTest(
        classes = TicketServiceApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE)
class TicketServiceContextTest {
    @Test
    void contextLoads() {}
}
