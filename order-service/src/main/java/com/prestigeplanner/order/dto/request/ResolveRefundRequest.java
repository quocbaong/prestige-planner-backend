package com.prestigeplanner.order.dto.request;

import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Optional operator note recorded when a refund work item is closed. It is the only free-text field
 * on the row, so it carries the bank reference or the reason the refund could not be completed.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ResolveRefundRequest {
    @Size(max = 1000)
    private String note;
}
