package com.prestigeplanner.event.unit;

import com.prestigeplanner.event.client.TicketAccessPort;
import com.prestigeplanner.event.dto.response.JoinMeetingResponse;
import com.prestigeplanner.event.dto.response.LiveAccessStatus;
import com.prestigeplanner.event.dto.response.LiveEventAccessResponse;
import com.prestigeplanner.event.entity.Event;
import com.prestigeplanner.event.entity.EventOnlineConfig;
import com.prestigeplanner.event.entity.EventOnlineSession;
import com.prestigeplanner.event.repository.EventOnlineConfigRepository;
import com.prestigeplanner.event.repository.EventOnlineSessionRepository;
import com.prestigeplanner.event.repository.EventRepository;
import com.prestigeplanner.event.service.impl.LiveGatekeeperServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class LiveGatekeeperServiceTest {

    @Mock
    private EventRepository events;
    @Mock
    private EventOnlineConfigRepository onlineConfigs;
    @Mock
    private EventOnlineSessionRepository sessions;
    @Mock
    private TicketAccessPort ticketClient;

    @InjectMocks
    private LiveGatekeeperServiceImpl gatekeeper;

    private UUID eventId;
    private String userEmail;
    private Event onlineEvent;
    private EventOnlineConfig onlineConfig;

    @BeforeEach
    void setUp() {
        eventId = UUID.randomUUID();
        userEmail = "attendee@example.test";

        onlineEvent = Event.builder()
                .id(eventId)
                .title("Hội thảo Công Nghệ 2026")
                .venue("Trực tuyến qua Zoom")
                .address("Online")
                .startDate(Instant.now().plus(20, ChronoUnit.MINUTES)) // opens in 20 mins (< 30 mins -> READY)
                .endDate(Instant.now().plus(2, ChronoUnit.HOURS))
                .build();

        onlineConfig = EventOnlineConfig.builder()
                .eventId(eventId)
                .platform("ZOOM")
                .meetingUrl("https://us02web.zoom.us/j/888999111")
                .meetingId("888 999 111")
                .passcode("secure123")
                .accessInstructions("Vui lòng bật camera khi vào phòng")
                .opensMinutesBefore(30)
                .build();
    }

    @Test
    void accessCheck_throws403_whenUserHasNoTicket() {
        when(events.findById(eventId)).thenReturn(Optional.of(onlineEvent));
        when(onlineConfigs.findByEventId(eventId)).thenReturn(Optional.of(onlineConfig));
        when(ticketClient.checkAccess(eventId, userEmail)).thenReturn(TicketAccessPort.TicketAccessSnapshot.notFound());

        assertThatThrownBy(() -> gatekeeper.checkAccess(eventId, userEmail, "session-1", false))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Bạn không sở hữu vé tham dự sự kiện này");
    }

    @Test
    void accessCheck_throws403_whenTicketNotActive() {
        when(events.findById(eventId)).thenReturn(Optional.of(onlineEvent));
        when(onlineConfigs.findByEventId(eventId)).thenReturn(Optional.of(onlineConfig));
        when(ticketClient.checkAccess(eventId, userEmail)).thenReturn(new TicketAccessPort.TicketAccessSnapshot(
                true, UUID.randomUUID(), "TKT-CANCELLED", "CANCELLED", userEmail, "User", null));

        assertThatThrownBy(() -> gatekeeper.checkAccess(eventId, userEmail, "session-1", false))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Vé của bạn không ở trạng thái hợp lệ");
    }

    @Test
    void accessCheck_returnsCountdown_whenBeforeOpeningWindow() {
        // Event starts in 60 mins -> opens in 30 mins (> 30 mins from now)
        onlineEvent.setStartDate(Instant.now().plus(60, ChronoUnit.MINUTES));
        when(events.findById(eventId)).thenReturn(Optional.of(onlineEvent));
        when(onlineConfigs.findByEventId(eventId)).thenReturn(Optional.of(onlineConfig));
        when(ticketClient.checkAccess(eventId, userEmail)).thenReturn(new TicketAccessPort.TicketAccessSnapshot(
                true, UUID.randomUUID(), "TKT-VALID-1", "ACTIVE", userEmail, "User", null));

        LiveEventAccessResponse response = gatekeeper.checkAccess(eventId, userEmail, "session-1", false);

        assertThat(response.getStatus()).isEqualTo(LiveAccessStatus.COUNTDOWN);
        assertThat(response.getOpensMinutesBefore()).isEqualTo(30);
        assertThat(response.getMessage()).contains("Cổng phòng họp sẽ mở trước giờ bắt đầu 30 phút");
    }

    @Test
    void accessCheck_returnsReady_whenWithinOpeningWindow() {
        when(events.findById(eventId)).thenReturn(Optional.of(onlineEvent));
        when(onlineConfigs.findByEventId(eventId)).thenReturn(Optional.of(onlineConfig));
        when(ticketClient.checkAccess(eventId, userEmail)).thenReturn(new TicketAccessPort.TicketAccessSnapshot(
                true, UUID.randomUUID(), "TKT-VALID-1", "ACTIVE", userEmail, "User", null));
        when(sessions.findByEventIdAndUserEmailIgnoreCase(eventId, userEmail)).thenReturn(Optional.empty());

        LiveEventAccessResponse response = gatekeeper.checkAccess(eventId, userEmail, "session-1", false);

        assertThat(response.getStatus()).isEqualTo(LiveAccessStatus.READY);
        assertThat(response.getTicketCode()).isEqualTo("TKT-VALID-1");
        assertThat(response.getPlatform()).isEqualTo("ZOOM");
        verify(sessions).save(any(EventOnlineSession.class));
    }

    @Test
    void accessCheck_returnsSessionConflict_whenAnotherDeviceActive() {
        when(events.findById(eventId)).thenReturn(Optional.of(onlineEvent));
        when(onlineConfigs.findByEventId(eventId)).thenReturn(Optional.of(onlineConfig));
        when(ticketClient.checkAccess(eventId, userEmail)).thenReturn(new TicketAccessPort.TicketAccessSnapshot(
                true, UUID.randomUUID(), "TKT-VALID-1", "ACTIVE", userEmail, "User", null));

        EventOnlineSession otherSession = EventOnlineSession.builder()
                .id(UUID.randomUUID())
                .eventId(eventId)
                .userEmail(userEmail)
                .sessionId("device-A")
                .lastHeartbeat(Instant.now()) // Fresh heartbeat (< 60s)
                .createdAt(Instant.now().minus(5, ChronoUnit.MINUTES))
                .build();
        when(sessions.findByEventIdAndUserEmailIgnoreCase(eventId, userEmail)).thenReturn(Optional.of(otherSession));

        LiveEventAccessResponse response = gatekeeper.checkAccess(eventId, userEmail, "device-B", false);

        assertThat(response.getStatus()).isEqualTo(LiveAccessStatus.SESSION_CONFLICT);
        assertThat(response.getMessage()).contains("Tài khoản của bạn đang truy cập phòng họp trên thiết bị khác");
    }

    @Test
    void joinMeeting_checksInAndReturnsConfidentialCredentials() {
        when(events.findById(eventId)).thenReturn(Optional.of(onlineEvent));
        when(onlineConfigs.findByEventId(eventId)).thenReturn(Optional.of(onlineConfig));
        when(ticketClient.checkAccess(eventId, userEmail)).thenReturn(new TicketAccessPort.TicketAccessSnapshot(
                true, UUID.randomUUID(), "TKT-VALID-1", "ACTIVE", userEmail, "User", null));
        when(ticketClient.onlineCheckIn(eventId, userEmail)).thenReturn(new TicketAccessPort.TicketAccessSnapshot(
                true, UUID.randomUUID(), "TKT-VALID-1", "USED", userEmail, "User", Instant.now()));
        when(sessions.findByEventIdAndUserEmailIgnoreCase(eventId, userEmail)).thenReturn(Optional.empty());

        JoinMeetingResponse response = gatekeeper.joinMeeting(eventId, userEmail, "session-1", "Chrome/Win", "127.0.0.1", false);

        assertThat(response.getMeetingToken()).startsWith("OTM-");
        assertThat(response.getMeetingUrl()).isEqualTo("https://us02web.zoom.us/j/888999111");
        assertThat(response.getMeetingId()).isEqualTo("888 999 111");
        assertThat(response.getPasscode()).isEqualTo("secure123");
        assertThat(response.getExpiresInSeconds()).isEqualTo(60);
        assertThat(response.getCheckedInAt()).isNotNull();

        verify(ticketClient).onlineCheckIn(eventId, userEmail);
        verify(sessions).save(any(EventOnlineSession.class));
    }
}
