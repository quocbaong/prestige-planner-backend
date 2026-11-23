package com.prestigeplanner.marketplace.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;

@Component
public class EventDirectoryClient {
    private final RestClient restClient;

    public EventDirectoryClient(
            @Value("${prestigeplanner.marketplace.event-service-url:http://localhost:8083}") String serviceUrl,
            @Value("${prestigeplanner.marketplace.event-service-token:local-event-token}") String serviceToken) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3000);
        factory.setReadTimeout(5000);
        restClient = RestClient.builder().baseUrl(serviceUrl).requestFactory(factory)
                .defaultHeader("X-Service-Token", serviceToken).build();
    }

    public EventDetails getEvent(String eventId) {
        try {
            EventDetails event = restClient.get()
                    .uri("/api/v1/internal/events/{eventId}/ownership", eventId)
                    .retrieve().body(EventDetails.class);
            if (event == null || event.eventId() == null || event.organizerId() == null
                    || event.title() == null || event.startDate() == null || event.endDate() == null) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                        "Không thể xác minh thông tin sự kiện, vui lòng thử lại sau");
            }
            return event;
        } catch (RestClientResponseException ex) {
            if (ex.getStatusCode().value() == 404) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Vui lòng chọn sự kiện của bạn", ex);
            }
            throw unavailable(ex);
        } catch (RestClientException ex) {
            throw unavailable(ex);
        }
    }

    private ResponseStatusException unavailable(Exception cause) {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "Không thể kết nối dịch vụ sự kiện, vui lòng thử lại sau", cause);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record EventDetails(String eventId, String organizerId, String title, String status,
                               String venue, String address, String city, Instant startDate, Instant endDate) {}
}
