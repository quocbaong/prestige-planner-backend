package com.eventhub.phase0;

import com.eventhub.web.controller.EventRegistrationController;
import com.eventhub.web.controller.OrganizerController;
import com.eventhub.web.controller.PublicEventController;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ControllerCharacterizationTest {
    @Test
    void publicEventContractHasSixReadRoutes() {
        assertEquals("/api/v1/events", PublicEventController.class.getAnnotation(RequestMapping.class).value()[0]);
        assertEquals(Set.of("", "/featured", "/upcoming", "/{slug}", "/{id}/schedules", "/{id}/timeline"),
                mappings(PublicEventController.class, GetMapping.class));
    }

    @Test
    void organizerEventContractKeepsCrudAndLifecycleRoutes() {
        assertEquals("/api/v1/organizer/events", OrganizerController.class.getAnnotation(RequestMapping.class).value()[0]);
        assertTrue(mappings(OrganizerController.class, PostMapping.class).contains(""));
        assertTrue(mappings(OrganizerController.class, GetMapping.class).contains(""));
        assertTrue(mappings(OrganizerController.class, PutMapping.class).contains("/{id}"));
        assertTrue(mappings(OrganizerController.class, DeleteMapping.class).contains("/{id}"));
        assertEquals(Set.of("/{id}/publish", "/{id}/submit-approval", "/{id}/toggle-sales"),
                mappings(OrganizerController.class, PatchMapping.class));
    }

    @Test
    void attendeeRegistrationContractKeepsRegisterAndConfirmRoutes() {
        assertEquals("/api/v1/events/{eventId}/registrations", EventRegistrationController.class.getAnnotation(RequestMapping.class).value()[0]);
        assertEquals(Set.of("/register", "/{registrationId}/confirm"),
                mappings(EventRegistrationController.class, PostMapping.class));
    }

    private Set<String> mappings(Class<?> type, Class<? extends java.lang.annotation.Annotation> annotation) {
        return Arrays.stream(type.getDeclaredMethods())
                .filter(method -> method.isAnnotationPresent(annotation))
                .map(method -> {
                    if (annotation == GetMapping.class) return firstOrEmpty(method.getAnnotation(GetMapping.class).value());
                    if (annotation == PostMapping.class) return firstOrEmpty(method.getAnnotation(PostMapping.class).value());
                    if (annotation == PutMapping.class) return firstOrEmpty(method.getAnnotation(PutMapping.class).value());
                    if (annotation == DeleteMapping.class) return firstOrEmpty(method.getAnnotation(DeleteMapping.class).value());
                    return firstOrEmpty(method.getAnnotation(PatchMapping.class).value());
                }).collect(Collectors.toSet());
    }

    private String firstOrEmpty(String[] values) { return values.length == 0 ? "" : values[0]; }
}
