package com.prestigeplanner.marketplace.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SubmitProposalRequest {

    @NotBlank(message = "requestId không được để trống")
    private String requestId;

    @NotNull(message = "Giá chào thầu không được để trống")
    @Positive(message = "Giá chào thầu phải lớn hơn 0")
    private Long proposedPrice;

    private Long depositAmount;

    @NotBlank(message = "Mô tả phương án & thiết bị không được để trống")
    private String scopeOfWork;

    private String serviceId;

    private String notes;

    private String vendorPhone;

    private String vendorEmail;

    private String vendorAvatar;
}

