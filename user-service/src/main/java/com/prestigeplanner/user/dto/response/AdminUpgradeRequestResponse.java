package com.prestigeplanner.user.dto.response;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.prestigeplanner.user.repository.UpgradeRequestRepository.AdminView;

public record AdminUpgradeRequestResponse(@JsonUnwrapped UpgradeRequestResponse request, String userEmail, String userCurrentRole) {
    public static AdminUpgradeRequestResponse from(AdminView view) {
        return new AdminUpgradeRequestResponse(UpgradeRequestResponse.from(view.getRequest()), view.getEmail(), view.getRole());
    }
}
