package com.prestigeplanner.marketplace.dto.request;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.*;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CreateReviewRequest {

    @NotBlank(message = "bookingId không được để trống")
    private String bookingId;

    @NotBlank(message = "serviceId không được để trống")
    private String serviceId;

    private String serviceName;
    private String vendorId;
    private String vendorName;

    private String organizerId;
    private String organizerName;

    @NotNull(message = "rating không được để trống")
    @Min(value = 1, message = "Số sao tối thiểu là 1")
    @Max(value = 5, message = "Số sao tối đa là 5")
    private Integer rating;

    private String tags;
    private String comment;
}

