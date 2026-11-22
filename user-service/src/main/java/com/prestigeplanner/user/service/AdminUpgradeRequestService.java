package com.prestigeplanner.user.service;

import com.prestigeplanner.user.dto.response.AdminUpgradeRequestResponse;
import com.prestigeplanner.user.storage.KycDocumentStorage.StoredDocument;
import java.util.List;
import java.util.UUID;

public interface AdminUpgradeRequestService {
    record PageResult(List<AdminUpgradeRequestResponse> content, int page, int size, long totalElements, int totalPages) {}
    record Document(StoredDocument stored, String name) {}
    PageResult list(String status, int page, int size);
    AdminUpgradeRequestResponse detail(UUID id);
    Document document(UUID id);
    AdminUpgradeRequestResponse approve(UUID id, UUID reviewer, String authorization);
    AdminUpgradeRequestResponse reject(UUID id, UUID reviewer, String note);
}
