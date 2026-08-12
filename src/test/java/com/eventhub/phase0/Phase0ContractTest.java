package com.eventhub.phase0;

import com.eventhub.web.advice.ErrorResponse;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class Phase0ContractTest {
    @Test
    void errorContractHasStableMinimumFields() {
        ErrorResponse response = new ErrorResponse("VALIDATION_FAILED", "Validation failed",
                UUID.randomUUID().toString(), Map.of("fields", Map.of("title", "must not be blank")));
        assertNotNull(response.code());
        assertNotNull(response.message());
        assertDoesNotThrow(() -> UUID.fromString(response.correlationId()));
        assertNotNull(response.details());
    }

    @Test
    void inventoryAndOpenApiSnapshotExist() {
        assertTrue(Files.exists(Path.of("docs/phase-0-inventory.md")));
        assertTrue(Files.exists(Path.of("docs/openapi/monolith-as-is.yaml")));
    }

    @Test
    void staticOpenApiContainsSeparateFeedbackActionRoute() throws Exception {
        String openApi = Files.readString(Path.of("docs/openapi/monolith-as-is.yaml"));
        assertTrue(openApi.contains("/admin/feedback:"));
        assertTrue(openApi.contains("/admin/feedback/action:"));
        assertFalse(openApi.contains("/admin/feedback: {get: {summary: Feedback}, post:"));
    }

    @Test
    void systemSettingsInventoryContainsEveryCurrentKey() throws Exception {
        String inventory = Files.readString(Path.of("docs/phase-0-inventory.md"));
        Set<String> keys = Set.of(
                "finance.currency",
                "finance.commissionRate",
                "finance.subscriptionPlan",
                "api.stripeActive",
                "api.sendGridActive",
                "security.twoFactorEnabled",
                "security.sessionTimeout",
                "security.minPasswordLength",
                "branding.primaryColor",
                "branding.fontFamily",
                "branding.logoUrl"
        );
        keys.forEach(key -> assertTrue(inventory.contains("`" + key + "`"), "Missing setting key: " + key));
    }
}
