package com.prestigeplanner.chat.integration;
import com.prestigeplanner.chat.ChatServiceApplication;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(classes = ChatServiceApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class ChatServiceContextTest {
    @Test
    void contextLoads() { }
}
