package com.prestigeplanner.payment.unit;

import com.prestigeplanner.payment.config.PaymentSecurityConfig;
import com.prestigeplanner.payment.config.PaymentServiceTokenFilter;
import com.prestigeplanner.payment.controller.PaymentWebhookController;
import com.prestigeplanner.payment.service.PaymentWebhookService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.server.ResponseStatusException;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The webhook URL is the one route in this service that must work without a token: the gateway has none to
 * send. What protects it is the provider's own signature check, so the interesting assertion here is the
 * one without a JWT -- if this ever gains an authentication requirement, every real webhook silently
 * starts failing at the gateway.
 */
@WebMvcTest(PaymentWebhookController.class)
@Import({PaymentSecurityConfig.class, PaymentServiceTokenFilter.class})
@TestPropertySource(properties = {"prestigeplanner.payment.persistence-enabled=true",
        "prestigeplanner.payment.service-token=test-token"})
class PaymentWebhookContractTest {
    @Autowired MockMvc mvc;
    @MockBean PaymentWebhookService webhooks;
    @MockBean JwtDecoder jwtDecoder;

    @Test
    void gatewayCanDeliverWithoutAToken() throws Exception {
        mvc.perform(post("/api/v1/payments/webhooks/PAYOS")
                        .contentType(APPLICATION_JSON)
                        .header("x-payos-signature", "whatever-the-gateway-sent")
                        .content("{\"code\":\"00\"}"))
                .andExpect(status().isOk());

        // The headers reach the adapter unchanged -- the signature lives there, not in this layer.
        verify(webhooks).handle(eq("PAYOS"), eq("{\"code\":\"00\"}"), anyMap());
    }

    @Test
    void aRefusedSignatureIsABadRequest() throws Exception {
        doThrow(new ResponseStatusException(HttpStatus.BAD_REQUEST, "Webhook verification failed"))
                .when(webhooks).handle(any(), any(), anyMap());

        mvc.perform(post("/api/v1/payments/webhooks/PAYOS")
                        .contentType(APPLICATION_JSON)
                        .header("x-payos-signature", "forged")
                        .content("{\"code\":\"00\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Webhook verification failed"));
    }

    @Test
    void anUnknownProviderIsABadRequest() throws Exception {
        doThrow(new IllegalArgumentException("Unsupported payment provider: NOPE"))
                .when(webhooks).handle(any(), any(), anyMap());

        mvc.perform(post("/api/v1/payments/webhooks/NOPE")
                        .contentType(APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void aDeliveryWithNoBodyIsStillRouted() throws Exception {
        // An empty body must reach the adapter, which is the only layer that can say whether a gateway
        // signs an empty payload. Rejecting it here would be this class inventing a rule.
        mvc.perform(post("/api/v1/payments/webhooks/PAYOS"))
                .andExpect(status().isOk());

        verify(webhooks).handle(eq("PAYOS"), eq(""), anyMap());
    }
}
