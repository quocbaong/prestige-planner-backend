package com.prestigeplanner.payment.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

@Component
public class MarketplaceBookingClient {
    private final RestClient client;
    private final String token;

    public MarketplaceBookingClient(RestClient.Builder builder,
            @Value("${prestigeplanner.payment.marketplace-service-url:http://localhost:8087}") String url,
            @Value("${prestigeplanner.payment.marketplace-token:}") String token,
            @Value("${prestigeplanner.clients.connect-timeout-ms:1000}") long connectTimeout,
            @Value("${prestigeplanner.clients.read-timeout-ms:2000}") long readTimeout) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(connectTimeout));
        factory.setReadTimeout(Duration.ofMillis(readTimeout));
        this.client = builder.baseUrl(url).requestFactory(factory).build();
        this.token = token;
    }

    public Eligibility eligibility(String bookingId) {
        try {
            Eligibility result = client.get().uri("/api/v1/internal/marketplace/bookings/{bookingId}/release-eligibility", bookingId)
                    .header("X-Service-Token", token).retrieve().body(Eligibility.class);
            if (result == null || !bookingId.equals(result.bookingId()) || result.outcome() == null)
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Không thể xác minh đơn dịch vụ");
            return result;
        } catch (RestClientException ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Không thể xác minh đơn dịch vụ", ex);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Eligibility(String bookingId, String status, UUID eventId, UUID organizerId, UUID vendorId,
                              BigDecimal quotedPrice, BigDecimal depositAmount, UUID depositPaymentId,
                              String outcome, String reason) { }
}
