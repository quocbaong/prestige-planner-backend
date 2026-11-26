package com.prestigeplanner.marketplace.dto.request;

import jakarta.validation.constraints.NotBlank;
import lombok.*;

import java.time.Instant;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CreateBookingRequest {

    @NotBlank(message = "ServiceId không được để trống")
    private String serviceId;

    private String serviceName;
    private String vendorId;
    private String vendorName;
    private String vendorPhone;
    private String vendorEmail;

    private String organizerId;
    private String organizerName;
    private String organizerPhone;
    private String organizerEmail;

    private String eventId;
    private String eventName;
    private String eventDate;
    private String eventLocation;
    private Instant serviceStartAt;
    private Instant serviceEndAt;

    private Long quotedPrice;
    private Long depositAmount;
    private String notes;
}
