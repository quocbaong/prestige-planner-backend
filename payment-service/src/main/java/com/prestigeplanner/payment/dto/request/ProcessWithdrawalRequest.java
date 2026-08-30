package com.prestigeplanner.payment.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.Data;

@Data
public class ProcessWithdrawalRequest {
    @NotBlank
    @Pattern(regexp = "COMPLETED|REJECTED")
    private String status;

    private String adminNote;
}
