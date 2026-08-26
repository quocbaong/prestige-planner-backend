package com.prestigeplanner.user.unit;

import com.prestigeplanner.user.config.SecurityConfig;
import com.prestigeplanner.user.controller.UserController;
import com.prestigeplanner.user.dto.response.NotificationRecipientResponse;
import com.prestigeplanner.user.dto.response.UserResponse;
import com.prestigeplanner.user.service.UserService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.UUID;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(UserController.class)
@Import(SecurityConfig.class)
class UserControllerContractTest {
    @Autowired MockMvc mvc;
    @MockBean UserService users;
    @MockBean JwtDecoder decoder;

    @Test
    void internalUserResponseKeepsProfileContract() throws Exception {
        UUID id = UUID.randomUUID();
        when(users.find(id)).thenReturn(new UserResponse(
                id, "user@example.test", "User Name", "ATTENDEE", false,
                "0900000000", null, "Ha Noi"));

        mvc.perform(get("/internal/users/{id}", id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id.toString()))
                .andExpect(jsonPath("$.email").value("user@example.test"))
                .andExpect(jsonPath("$.fullName").value("User Name"))
                .andExpect(jsonPath("$.role").value("ATTENDEE"))
                .andExpect(jsonPath("$.isVerified").value(false))
                .andExpect(jsonPath("$.phone").value("0900000000"))
                .andExpect(jsonPath("$.address").value("Ha Noi"));
    }

    @Test
    void notificationRecipientResponseKeepsRecipientContract() throws Exception {
        UUID id = UUID.randomUUID();
        when(users.notificationRecipients("all"))
                .thenReturn(List.of(new NotificationRecipientResponse(
                        id, "user@example.test", "User Name", "ATTENDEE")));

        mvc.perform(get("/internal/notification-recipients").param("target", "all"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(id.toString()))
                .andExpect(jsonPath("$[0].email").value("user@example.test"))
                .andExpect(jsonPath("$[0].fullName").value("User Name"))
                .andExpect(jsonPath("$[0].role").value("ATTENDEE"));
    }
}
