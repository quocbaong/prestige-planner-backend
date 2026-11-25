package com.prestigeplanner.ticket.unit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.ticket.config.AiReadGrantFilter;
import com.prestigeplanner.ticket.controller.TicketAiReadController;
import com.prestigeplanner.ticket.entity.Ticket;
import com.prestigeplanner.ticket.entity.TicketType;
import com.prestigeplanner.ticket.repository.TicketRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

class TicketAiReadProjectionTest {
    private final EntityManager em = mock(EntityManager.class);
    private final TicketRepository repository = mock(TicketRepository.class);
    private final TicketAiReadController controller = new TicketAiReadController(em, repository);
    private final ObjectMapper json = new ObjectMapper();
    private final UUID owner = UUID.randomUUID();
    private MockHttpServletRequest request() { var r = new MockHttpServletRequest(); r.setAttribute(AiReadGrantFilter.SUBJECT, owner.toString()); return r; }
    @SuppressWarnings("unchecked") private TypedQuery<Object[]> query() {
        var q = (TypedQuery<Object[]>) mock(TypedQuery.class);
        when(em.createQuery(anyString(), eq(Object[].class))).thenReturn(q);
        when(q.setParameter(anyString(), any())).thenReturn(q);
        when(q.setFirstResult(anyInt())).thenReturn(q); when(q.setMaxResults(anyInt())).thenReturn(q);
        return q;
    }
    @Test void detailTransferAndRevocationOnlyExposeWhitelist() throws Exception {
        var q = query(); var ticket = Ticket.builder().id(UUID.randomUUID()).ownerId(owner).eventId(UUID.randomUUID()).registrationId(UUID.randomUUID()).status("ACTIVE").ticketCode("secret").holderEmail("bob@gmail.com").holderName("Bob").transferredAt(Instant.now()).build();
        var type = TicketType.builder().name("VIP").build();
        when(q.getResultList()).thenReturn(Collections.singletonList(new Object[]{ticket, type}));
        var result = controller.detail(ticket.getId(), request());
        assertEquals("b***@gmail.com", result.get("recipientEmailMasked")); assertEquals("Bob", result.get("recipientName")); assertNotNull(result.get("transferredAt"));
        assertFalse(result.containsKey("ticketCode")); assertFalse(result.containsKey("holderEmail")); assertFalse(result.containsKey("qrCodeToken")); assertFalse(result.containsKey("qrImageUrl")); assertFalse(result.containsKey("holderPhone")); assertFalse(result.containsKey("checkedInBy"));
        ticket.setTransferredAt(null); result = controller.detail(ticket.getId(), request());
        assertFalse(result.containsKey("transferredAt")); assertFalse(result.containsKey("recipientName")); assertFalse(result.containsKey("recipientEmailMasked"));
        when(q.getResultList()).thenReturn(List.of()); assertThrows(ResponseStatusException.class, () -> controller.detail(ticket.getId(), request()));
        verify(q, atLeastOnce()).setParameter("owner", owner);
    }
    @Test void ownershipAndPageCap() throws Exception {
        var id = UUID.randomUUID(); var t = Ticket.builder().id(id).ownerId(owner).transferredAt(Instant.now()).build();
        when(repository.findById(id)).thenReturn(Optional.of(t));
        var a = json.readTree("{\"subjectId\":\"" + owner + "\",\"ids\":[\"" + id + "\"]}");
        assertEquals(true, ((List<?>)controller.ownership(a).get("results")).stream().map(x -> ((Map<?,?>)x).get("owned")).findFirst().orElseThrow());
        var b = json.readTree("{\"subjectId\":\"" + UUID.randomUUID() + "\",\"ids\":[\"" + id + "\"]}");
        assertEquals(false, ((Map<?,?>)((List<?>)controller.ownership(b).get("results")).get(0)).get("owned"));
        var q = query(); var type = TicketType.builder().name("VIP").build();
        List<Object[]> rows = new ArrayList<>(); for (int i=0;i<11;i++) rows.add(new Object[]{Ticket.builder().id(UUID.randomUUID()).build(),type});
        when(q.getResultList()).thenReturn(rows);
        var page = controller.search(json.readTree("{}"), request()); assertEquals(10, ((List<?>)page.get("items")).size()); assertEquals(true,page.get("hasMore")); assertNotNull(page.get("nextCursor"));
    }
}
