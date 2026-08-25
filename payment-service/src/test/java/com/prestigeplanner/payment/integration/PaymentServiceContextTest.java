package com.prestigeplanner.payment.integration;
import com.prestigeplanner.payment.PaymentServiceApplication;
import com.prestigeplanner.payment.config.ProductionSecretGuard;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(classes = PaymentServiceApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class PaymentServiceContextTest {
    @Test
    void contextLoads() { }
}
