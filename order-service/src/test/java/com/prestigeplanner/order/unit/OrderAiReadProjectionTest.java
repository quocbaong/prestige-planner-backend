package com.prestigeplanner.order.unit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.order.config.AiReadGrantFilter;
import com.prestigeplanner.order.controller.AiReadOrderController;
import com.prestigeplanner.order.dto.response.RegistrationDetailResponse;
import com.prestigeplanner.order.dto.response.OrderTicketItemResponse;
import com.prestigeplanner.order.entity.Registration;
import com.prestigeplanner.order.repository.RegistrationItemRepository;
import com.prestigeplanner.order.repository.RegistrationRepository;
import com.prestigeplanner.order.service.RegistrationService;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

class OrderAiReadProjectionTest {
    @Test void ownershipPaginationAndWhitelist() throws Exception {
        var service = mock(RegistrationService.class); var repo = mock(RegistrationRepository.class); var items = mock(RegistrationItemRepository.class);
        var controller = new AiReadOrderController(service, repo, items); var json = new ObjectMapper();
        UUID a = UUID.randomUUID(), b = UUID.randomUUID(), id = UUID.randomUUID();
        var request = new MockHttpServletRequest(); request.setAttribute(AiReadGrantFilter.SUBJECT, a.toString());
        when(repo.findById(id)).thenReturn(Optional.of(Registration.builder().id(id).attendeeId(b).build()));
        var denied = assertThrows(ResponseStatusException.class, () -> controller.detail(id, request));
        var missing = assertThrows(ResponseStatusException.class, () -> controller.detail(UUID.randomUUID(), request));
        assertEquals(denied.getStatusCode(), missing.getStatusCode()); assertEquals(denied.getReason(), missing.getReason());
        assertEquals(false, ((Map<?, ?>)((List<?>)controller.ownership(json.readTree("{\"subjectId\":\""+a+"\",\"ids\":[\""+id+"\"]}")).get("results")).get(0)).get("owned"));
        List<RegistrationDetailResponse> rows = new ArrayList<>();
        for (int i = 0; i < 11; i++) rows.add(RegistrationDetailResponse.builder().id(UUID.randomUUID()).eventId(UUID.randomUUID()).eventStartDate(Instant.now().plusSeconds(i + 1)).status("CONFIRMED").attendeeEmail("secret").notes("secret").couponCode("secret").tickets(List.of(OrderTicketItemResponse.builder().id(UUID.randomUUID()).ticketCode("secret").qrCodeToken("secret").holderEmail("secret").build())).build());
        when(service.mine(a)).thenReturn(rows);
        var response = controller.search(json.readTree("{}"), request);
        assertEquals(10, ((List<?>)response.get("items")).size()); assertEquals(true, response.get("hasMore"));
        String serialized = new ObjectMapper().findAndRegisterModules().writeValueAsString(response);
        assertTrue(serialized.contains("CONFIRMED"));
        for (String forbidden : List.of("qr", "ticketCode", "paymentUrl", "attendeeEmail", "attendeeName", "notes", "couponCode")) assertFalse(serialized.contains(forbidden));
    }
}
