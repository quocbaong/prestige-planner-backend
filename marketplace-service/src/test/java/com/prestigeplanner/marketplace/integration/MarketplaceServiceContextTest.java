package com.prestigeplanner.marketplace.integration;
import com.prestigeplanner.marketplace.MarketplaceServiceApplication;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(classes = MarketplaceServiceApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class MarketplaceServiceContextTest {
    @Test
    void contextLoads() { }
}
