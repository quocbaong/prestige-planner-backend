package com.prestigeplanner.payment.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class ProcessWithdrawalRequest {
    /**
     * {@code PROCESSING} records that an admin has taken the request and started the bank transfer; it
     * moves no money and emits no event. {@code COMPLETED} and {@code REJECTED} settle it. Accepting
     * {@code COMPLETED} straight from {@code PENDING} keeps the one-click flow that existed before the
     * intermediate state was observable.
     */
    @NotBlank
    @Pattern(regexp = "PROCESSING|COMPLETED|REJECTED")
    private String status;

    private String adminNote;

    /**
     * The bank's own reference for the transfer. Recorded on completion so a payout can be traced from
     * this service back to a statement line; optional because some banks only issue one after settlement.
     */
    @Size(max = 200)
    private String transferReference;
}
