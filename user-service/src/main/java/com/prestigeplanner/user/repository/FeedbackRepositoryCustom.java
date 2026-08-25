package com.prestigeplanner.user.repository;

import com.prestigeplanner.user.dto.response.FeedbackRowResponse;

import java.util.List;
import java.util.UUID;

public interface FeedbackRepositoryCustom {
    List<FeedbackRowResponse> findRows();

    void createSeed(String name, String message, String category);

    int resolve(UUID id, String action, String reply);
}
