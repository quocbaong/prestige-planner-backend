package com.prestigeplanner.event.unit;

import com.prestigeplanner.event.controller.EventObligationsController;
import com.prestigeplanner.event.entity.Event;
import com.prestigeplanner.event.entity.EventStatus;
import com.prestigeplanner.event.repository.EventRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.data.jpa.repository.Query;
import org.springframework.test.web.servlet.MockMvc;

import java.sql.DriverManager;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers = EventObligationsController.class,
        properties = "prestigeplanner.event.compatibility-token=test-token")
@AutoConfigureMockMvc(addFilters = false)
class EventObligationsControllerTest {
    private static final UUID ORGANIZER = UUID.randomUUID();
    private static final String URL = "/api/v1/internal/events/obligations";
    @Autowired private MockMvc mvc;
    @MockBean private EventRepository repository;

    @BeforeEach
    void setup() throws Exception {
        try (var connection = DriverManager.getConnection("jdbc:h2:mem:obligations;DB_CLOSE_DELAY=-1")) {
            connection.createStatement().execute("drop table if exists events");
            connection.createStatement().execute("create table events (id uuid, organizer_id uuid, title varchar, status varchar, end_date timestamp with time zone)");
        }
        String sql = EventRepository.class.getMethod("findOpenObligations", UUID.class, Instant.class)
                .getAnnotation(Query.class).value().replace(":organizerId", "?").replace(":now", "?");
        when(repository.findOpenObligations(any(), any())).thenAnswer(invocation -> {
            List<Event> events = new ArrayList<>();
            try (var connection = DriverManager.getConnection("jdbc:h2:mem:obligations;DB_CLOSE_DELAY=-1");
                 var statement = connection.prepareStatement(sql)) {
                statement.setObject(1, invocation.getArgument(0));
                statement.setTimestamp(2, Timestamp.from(invocation.getArgument(1)));
                try (var rows = statement.executeQuery()) {
                    while (rows.next()) {
                        events.add(Event.builder().id(rows.getObject("id", UUID.class))
                                .title(rows.getString("title"))
                                .status(EventStatus.valueOf(rows.getString("status")))
                                .endDate(rows.getTimestamp("end_date").toInstant()).build());
                    }
                }
            }
            return events;
        });
    }

    @Test
    void missingOrWrongTokenIsForbidden() throws Exception {
        mvc.perform(get(URL).param("organizerId", ORGANIZER.toString())).andExpect(status().isForbidden());
        mvc.perform(get(URL).param("organizerId", ORGANIZER.toString()).header("X-Service-Token", "wrong"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(repository);
    }

    @Test
    void draftAndCancelledDoNotBlock() throws Exception {
        insert(EventStatus.DRAFT, Instant.now().plusSeconds(3600), ORGANIZER);
        insert(EventStatus.CANCELLED, Instant.now().plusSeconds(3600), ORGANIZER);
        assertClear();
    }

    @Test
    void onSaleBlocks() throws Exception {
        UUID id = insert(EventStatus.ON_SALE, Instant.now().minusSeconds(3600), ORGANIZER);
        insert(EventStatus.ON_SALE, Instant.now().plusSeconds(3600), UUID.randomUUID());
        mvc.perform(get(URL).param("organizerId", ORGANIZER.toString()).header("X-Service-Token", "test-token"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.clear").value(false))
                .andExpect(jsonPath("$.blockers[0].source").value("event-service"))
                .andExpect(jsonPath("$.blockers[0].code").value("OPEN_EVENTS"))
                .andExpect(jsonPath("$.blockers[0].message").value("Còn 1 sự kiện chưa kết thúc"))
                .andExpect(jsonPath("$.blockers[0].count").value(1))
                .andExpect(jsonPath("$.blockers[0].items[0].id").value(id.toString()))
                .andExpect(jsonPath("$.blockers[0].items[0].title").value("Event"))
                .andExpect(jsonPath("$.blockers[0].items[0].status").value("ON_SALE"))
                .andExpect(jsonPath("$.blockers[0].items[0].endDate").exists());
    }

    @Test
    void futureCompletedBlocks() throws Exception {
        insert(EventStatus.COMPLETED, Instant.now().plusSeconds(3600), ORGANIZER);
        mvc.perform(get(URL).param("organizerId", ORGANIZER.toString()).header("X-Service-Token", "test-token"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.clear").value(false))
                .andExpect(jsonPath("$.blockers[0].count").value(1));
    }

    @Test
    void pastCompletedIsClear() throws Exception {
        insert(EventStatus.COMPLETED, Instant.now().minusSeconds(3600), ORGANIZER);
        assertClear();
    }

    private void assertClear() throws Exception {
        mvc.perform(get(URL).param("organizerId", ORGANIZER.toString()).header("X-Service-Token", "test-token"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.clear").value(true))
                .andExpect(jsonPath("$.blockers").isEmpty());
    }

    private UUID insert(EventStatus status, Instant endDate, UUID organizer) throws Exception {
        UUID id = UUID.randomUUID();
        try (var connection = DriverManager.getConnection("jdbc:h2:mem:obligations;DB_CLOSE_DELAY=-1");
             var statement = connection.prepareStatement("insert into events values (?, ?, ?, ?, ?)")) {
            statement.setObject(1, id);
            statement.setObject(2, organizer);
            statement.setString(3, "Event");
            statement.setString(4, status.name());
            statement.setTimestamp(5, Timestamp.from(endDate));
            statement.executeUpdate();
        }
        return id;
    }
}
