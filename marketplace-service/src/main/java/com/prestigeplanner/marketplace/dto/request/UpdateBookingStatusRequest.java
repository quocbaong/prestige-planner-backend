package com.prestigeplanner.marketplace.dto.request;

import jakarta.validation.constraints.NotBlank;
import lombok.*;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UpdateBookingStatusRequest {

    @NotBlank(message = "Trạng thái không được để trống")
    private String status;
}
