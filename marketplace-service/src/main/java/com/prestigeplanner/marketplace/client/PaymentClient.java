package com.prestigeplanner.marketplace.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.marketplace.entity.ServiceBooking;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;

@Component
public class PaymentClient {
    private final RestClient payments;
    private final ObjectMapper json;

    public PaymentClient(ObjectMapper json,
            @Value("${prestigeplanner.marketplace.payment-service-url:http://localhost:8086}") String url,
            @Value("${prestigeplanner.marketplace.payment-service-token:local-payment-token}") String token) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3000);
        // payment-service calls PayOS and user-service before answering; the first call after a restart
        // runs cold and took over 5s locally. Stays under the web client's 15s.
        factory.setReadTimeout(10000);
        payments = RestClient.builder().baseUrl(url).requestFactory(factory)
                .defaultHeader("X-Service-Token", token).build();
        this.json = json;
    }

    public Authorization authorize(ServiceBooking booking, String paymentId, Long amount, String kind) {
        var request = new AuthorizationRequest(paymentId, booking.getOrganizerId(), booking.getEventId(),
                booking.getOrganizerId(), amount,
                "DEPOSIT".equals(kind) ? "Thanh toán cọc dịch vụ" : "Thanh toán phần còn thiếu",
                "PAYOS", "SERVICE_BOOKING", "VENDOR", booking.getVendorId(), booking.getId(), kind);
        try {
            Authorization response = payments.post().uri("/api/v1/internal/payments/authorize")
                    .body(request).retrieve().body(Authorization.class);
            if (response == null || response.status() == null
                    || ((response.paymentUrl() == null || response.paymentUrl().isBlank()) && !"SUCCEEDED".equals(response.status()))) {
                throw new PaymentServiceException(HttpStatus.BAD_GATEWAY,
                        "Dịch vụ thanh toán trả về dữ liệu không hợp lệ", null);
            }
            return response;
        } catch (RestClientResponseException ex) {
            throw new PaymentServiceException(ex.getStatusCode(), message(ex), ex);
        } catch (RestClientException ex) {
            throw new PaymentServiceException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Không thể kết nối dịch vụ thanh toán, vui lòng thử lại sau", ex);
        }
    }

    public String cancel(String paymentId) {
        Cancellation result = payments.post().uri("/api/v1/internal/payments/{id}/cancel", paymentId)
                .body(java.util.Map.of("reason", "Đơn dịch vụ đã hủy"))
                .retrieve().body(Cancellation.class);
        if (result == null || result.status() == null) throw new IllegalStateException("Missing payment cancellation status");
        return result.status();
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Cancellation(String status, String message) { }

    private String message(RestClientResponseException ex) {
        String body = ex.getResponseBodyAsString();
        try {
            var node = json.readTree(body);
            for (String field : new String[]{"message", "detail", "reason"}) {
                String value = node == null ? "" : node.path(field).asText("");
                if (!value.isBlank()) return value;
            }
        } catch (java.io.IOException ignored) {
            // Some upstream failures have a plain-text body.
        }
        return body.isBlank() ? "Dịch vụ thanh toán từ chối yêu cầu" : body;
    }

    public record AuthorizationRequest(String registrationId, String userId, String eventId, String organizerId,
                                       Long amount, String description, String provider, String purpose,
                                       String payeeType, String vendorId, String bookingId, String paymentKind) { }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Authorization(String paymentId, String paymentUrl, String status, String qrCode,
                                String accountNumber, String accountName, String bin, Long amount, String description,
                                Long orderCode, Long expiredAt) { }

    public static class PaymentServiceException extends ResponseStatusException {
        public PaymentServiceException(HttpStatusCode status, String message, Throwable cause) {
            super(status, message, cause);
        }
    }
}
