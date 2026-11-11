package com.prestigeplanner.order.service;

import com.prestigeplanner.order.dto.response.RefundRequestResponse;

import java.util.List;
import java.util.UUID;

public interface RefundAdminService {
    /**
     * @param status {@code REQUIRED}, {@code RESOLVED} or {@code ALL}; blank means {@code REQUIRED}.
     */
    List<RefundRequestResponse> queue(String status);

    RefundRequestResponse resolve(UUID id, UUID resolvedBy, String note);
}
