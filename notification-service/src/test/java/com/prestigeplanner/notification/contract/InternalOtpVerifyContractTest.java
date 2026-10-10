package com.prestigeplanner.notification.contract;

import com.prestigeplanner.notification.config.SecurityConfig;
import com.prestigeplanner.notification.controller.InternalNotificationController;
import com.prestigeplanner.notification.service.EmailDeliveryService;
import com.prestigeplanner.notification.service.NotificationEventService;
import com.prestigeplanner.notification.service.OtpChallengeService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.server.ResponseStatusException;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The contract auth-service codes against: it reads the status code and nothing else, so each
 * outcome the two services rely on has to be pinned here.
 */
@WebMvcTest(InternalNotificationController.class)
@Import(SecurityConfig.class)
@TestPropertySource(properties = "prestigeplanner.notification.internal-token=test-internal-token")
class InternalOtpVerifyContractTest {
    private static final String TOKEN = "test-internal-token";
    private static final String VERIFY_PATH = "/internal/notifications/otp/verify";
    private static final String BODY =
            "{\"email\":\"user@example.test\",\"otpType\":\"registration\",\"otp\":\"123456\",\"consume\":true}";

    @Autowired MockMvc mvc;
    @MockBean NotificationEventService events;
    @MockBean EmailDeliveryService emails;
    @MockBean OtpChallengeService challenges;
    @MockBean JwtDecoder jwtDecoder;

    @Test
    void acceptedCodeReturns200AndIsForwardedVerbatim() throws Exception {
        mvc.perform(
                        post(VERIFY_PATH)
                                .header("X-Notification-Internal-Token", TOKEN)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(BODY))
                .andExpect(status().isOk());

        verify(challenges).verify("user@example.test", "registration", "123456", true);
    }

    @Test
    void rejectedOrExpiredCodeReturns400() throws Exception {
        doThrow(new ResponseStatusException(HttpStatus.BAD_REQUEST, "rejected"))
                .when(challenges)
                .verify(anyString(), anyString(), any(), anyBoolean());

        mvc.perform(
                        post(VERIFY_PATH)
                                .header("X-Notification-Internal-Token", TOKEN)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(BODY))
                .andExpect(status().isBadRequest());
    }

    @Test
    void lockedChallengeReturns429() throws Exception {
        doThrow(new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "locked"))
                .when(challenges)
                .verify(anyString(), anyString(), any(), anyBoolean());

        mvc.perform(
                        post(VERIFY_PATH)
                                .header("X-Notification-Internal-Token", TOKEN)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(BODY))
                .andExpect(status().isTooManyRequests());
    }

    @Test
    void missingOrWrongTokenIsDeniedBeforeAnyChallengeIsTouched() throws Exception {
        mvc.perform(
                        post(VERIFY_PATH)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(BODY))
                .andExpect(status().isForbidden());
        mvc.perform(
                        post(VERIFY_PATH)
                                .header("X-Notification-Internal-Token", "not-the-token")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(BODY))
                .andExpect(status().isForbidden());

        verify(challenges, never()).verify(anyString(), anyString(), any(), anyBoolean());
    }
}
