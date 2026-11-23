package com.prestigeplanner.payment.dto.response;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class WithdrawalResponse {
    private UUID id;
    private String payeeType;
    private UUID payeeId;
    private BigDecimal amount;
    private String bankName;
    private String bankAccount;
    private String accountOwner;
    private String status;
    private String note;
    private String transferReference;
    private boolean hasProof;
    private Instant requestedAt;
    private Instant processingStartedAt;
    private Instant processedAt;
    private Instant paidAt;
    private Instant createdAt;

    /** Compatibility alias for clients that still read adminNote; note remains the canonical field. */
    @JsonProperty("adminNote")
    public String getAdminNote() {
        return note;
    }
}
