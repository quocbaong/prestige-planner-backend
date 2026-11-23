package com.prestigeplanner.marketplace.unit;

import com.prestigeplanner.marketplace.client.PaymentClient;
import com.prestigeplanner.marketplace.controller.MarketplaceController;
import com.prestigeplanner.marketplace.entity.ServiceBooking;
import com.prestigeplanner.marketplace.repository.ServiceBookingRepository;
import com.prestigeplanner.marketplace.security.TrustedIdentity;
import com.prestigeplanner.marketplace.service.BookingCommandService;
import com.prestigeplanner.marketplace.service.BookingPaymentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class BookingPaymentEndpointTest {
    private final ServiceBookingRepository repository = mock(ServiceBookingRepository.class);
    private final PaymentClient client = mock(PaymentClient.class);
    private final TrustedIdentity identity = mock(TrustedIdentity.class);
    private final Jwt jwt = mock(Jwt.class);
    private ServiceBooking booking;
    private MockMvc mvc;
    private static final String BASE = "/api/v1/marketplace/bookings/SB-1";

    @BeforeEach
    void setup() {
        booking = ServiceBooking.builder().id("SB-1").organizerId("organizer").vendorId("vendor")
                .eventId("event").depositAmount(300000L).quotedPrice(1000000L).status("ACCEPTED").build();
        when(repository.findForUpdate("SB-1")).thenReturn(Optional.of(booking));
        when(repository.findById("SB-1")).thenReturn(Optional.of(booking));
        when(repository.save(any())).thenAnswer(i -> i.getArgument(0));
        when(identity.require(any())).thenReturn(jwt);
        actor("ORGANIZER", "organizer");
        when(client.authorize(any(), anyString(), anyLong(), anyString()))
                .thenReturn(new PaymentClient.Authorization("provider-reference", "https://pay.payos.vn/real-link", "PENDING", null, null, null, null, null, null, null, null));
        var payments = new BookingPaymentService(repository, client);
        mvc = MockMvcBuilders.standaloneSetup(new MarketplaceController(null, identity,
                new BookingCommandService(repository, mock(com.prestigeplanner.marketplace.client.EventDirectoryClient.class), mock(com.prestigeplanner.marketplace.service.BookingLinkCancellationService.class)), payments, null, null)).build();
    }

    private void actor(String role, String id) {
        when(jwt.getClaimAsString("role")).thenReturn(role);
        when(jwt.getClaimAsString("userId")).thenReturn(id);
    }

    @Test
    void depositUsesStoredAmountAndDeterministicIdAndDoesNotConfirm() throws Exception {
        String id = BookingPaymentService.paymentId("SB-1", "DEPOSIT");
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(post(BASE + "/deposit-payment")).andExpect(status().isOk())
                    .andExpect(jsonPath("$.bookingId").value("SB-1"))
                    .andExpect(jsonPath("$.paymentId").value(id))
                    .andExpect(jsonPath("$.amount").value(300000))
                    .andExpect(jsonPath("$.status").value("PENDING"))
                    .andExpect(jsonPath("$.paymentUrl").value("https://pay.payos.vn/real-link"));
        }
        verify(client, times(2)).authorize(booking, id, 300000L, "DEPOSIT");
        assertEquals(id, booking.getDepositPaymentId());
        assertEquals("ACCEPTED", booking.getStatus());
        assertNull(booking.getDepositPaidAt());
    }

    @ParameterizedTest
    @ValueSource(strings = {"deposit", "shortfall"})
    void returnsPaymentInstructionsForEachBookingPayment(String kind) throws Exception {
        booking.setShortfallAmount(50000L);
        String body = """
                {"paymentId":"provider-reference","paymentUrl":"https://pay.payos.vn/real-link",
                 "status":"PENDING","qrCode":"qr-payload","accountNumber":"123456",
                 "accountName":"ACCOUNT NAME","bin":"970422","description":"Deposit",
                 "orderCode":1234567890123,"expiredAt":1800000000,"amount":1,"message":"ok"}
                """;
        var upstream = new com.fasterxml.jackson.databind.ObjectMapper().readValue(body, PaymentClient.Authorization.class);
        when(client.authorize(any(), anyString(), anyLong(), anyString())).thenReturn(upstream);
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(post(BASE + "/" + kind + "-payment")).andExpect(status().isOk())
                    .andExpect(jsonPath("$.paymentUrl").value("https://pay.payos.vn/real-link"))
                    .andExpect(jsonPath("$.amount").value(kind.equals("deposit") ? 300000 : 50000))
                    .andExpect(jsonPath("$.qrCode").value("qr-payload"))
                    .andExpect(jsonPath("$.accountNumber").value("123456"))
                    .andExpect(jsonPath("$.accountName").value("ACCOUNT NAME"))
                    .andExpect(jsonPath("$.bin").value("970422"))
                    .andExpect(jsonPath("$.description").value("Deposit"))
                    .andExpect(jsonPath("$.orderCode").value(1234567890123L))
                    .andExpect(jsonPath("$.expiredAt").value(1800000000L));
        }
        verify(client, times(2)).authorize(eq(booking), eq(BookingPaymentService.paymentId("SB-1", kind.toUpperCase())),
                eq(kind.equals("deposit") ? 300000L : 50000L), eq(kind.toUpperCase()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"REQUESTED", "CONFIRMED", "IN_PROGRESS", "COMPLETED", "WORK_ACCEPTED", "DISPUTED", "REFUNDED", "CANCELLED"})
    void depositRejectsOtherStates(String state) throws Exception {
        booking.setStatus(state);
        mvc.perform(post(BASE + "/deposit-payment")).andExpect(status().isConflict());
        verifyNoInteractions(client);
    }

    @Test
    void onlyOwnOrganizerCanPay() throws Exception {
        for (String role : new String[]{"ORGANIZER", "VENDOR", "ADMIN", "ATTENDEE"}) {
            actor(role, "other");
            mvc.perform(post(BASE + "/deposit-payment")).andExpect(status().isForbidden());
            mvc.perform(post(BASE + "/shortfall-payment")).andExpect(status().isForbidden());
        }
        actor("VENDOR", "vendor");
        mvc.perform(post(BASE + "/deposit-payment")).andExpect(status().isForbidden());
        verifyNoInteractions(client);
    }

    @Test
    void shortfallUsesItsOwnAmountAndIdOnlyWhileUnpaid() throws Exception {
        booking.setStatus("WORK_ACCEPTED");
        mvc.perform(post(BASE + "/shortfall-payment")).andExpect(status().isConflict());
        booking.setShortfallAmount(0L);
        mvc.perform(post(BASE + "/shortfall-payment")).andExpect(status().isConflict());
        booking.setShortfallAmount(-1L);
        mvc.perform(post(BASE + "/shortfall-payment")).andExpect(status().isConflict());
        booking.setShortfallAmount(50000L);
        String id = BookingPaymentService.paymentId("SB-1", "SHORTFALL");
        mvc.perform(post(BASE + "/shortfall-payment")).andExpect(status().isOk())
                .andExpect(jsonPath("$.amount").value(50000)).andExpect(jsonPath("$.paymentId").value(id));
        verify(client).authorize(booking, id, 50000L, "SHORTFALL");
        assertNotEquals(BookingPaymentService.paymentId("SB-1", "DEPOSIT"), id);
        assertNull(booking.getShortfallPaidAt());
        booking.setShortfallPaidAt(Instant.now());
        mvc.perform(post(BASE + "/shortfall-payment")).andExpect(status().isConflict());
        verifyNoMoreInteractions(client);
    }

    @Test
    void upstreamStatusAndVietnameseMessageReachCaller() throws Exception {
        when(client.authorize(any(), anyString(), anyLong(), anyString())).thenThrow(
                new PaymentClient.PaymentServiceException(HttpStatus.CONFLICT, "Thanh toán đang xử lý", null));
        mvc.perform(post(BASE + "/deposit-payment")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("Thanh toán đang xử lý"))
                .andExpect(jsonPath("$.paymentUrl").doesNotExist());
    }

    @Test
    void getIsRestrictedAndIncludesPaymentFields() throws Exception {
        booking.setDepositPaymentId(BookingPaymentService.paymentId("SB-1", "DEPOSIT"));
        booking.setShortfallPaymentId(BookingPaymentService.paymentId("SB-1", "SHORTFALL"));
        booking.setShortfallAmount(50000L);
        booking.setDepositPaidAt(Instant.parse("2026-11-23T00:00:00Z"));
        booking.setShortfallPaidAt(Instant.parse("2026-11-24T00:00:00Z"));
        for (String[] actor : new String[][]{{"ORGANIZER", "organizer"}, {"VENDOR", "vendor"}, {"ADMIN", "admin"}, {"ROLE_ADMIN", "admin"}}) {
            actor(actor[0], actor[1]);
            mvc.perform(get(BASE)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.depositPaymentId").value(booking.getDepositPaymentId()))
                    .andExpect(jsonPath("$.depositPaidAt").exists())
                    .andExpect(jsonPath("$.shortfallPaymentId").value(booking.getShortfallPaymentId()))
                    .andExpect(jsonPath("$.shortfallAmount").value(50000))
                    .andExpect(jsonPath("$.shortfallPaidAt").exists());
        }
        for (String role : new String[]{"ORGANIZER", "VENDOR", "ATTENDEE"}) {
            actor(role, "other");
            mvc.perform(get(BASE)).andExpect(status().isForbidden());
        }
    }

    @Test
    void verifyDepositRouteIsGoneAndPatchNeverConfirms() throws Exception {
        actor("ADMIN", "admin");
        mvc.perform(post("/api/v1/marketplace/admin/bookings/SB-1/verify-deposit")).andExpect(status().isNotFound());
        for (String role : new String[]{"ADMIN", "ORGANIZER"}) {
            actor(role, "organizer");
            mvc.perform(patch(BASE + "/status").contentType("application/json").content("{\"status\":\"CONFIRMED\"}"))
                    .andExpect(status().isForbidden());
        }
        actor("VENDOR", "vendor");
        booking.setStatus("REQUESTED");
        mvc.perform(patch(BASE + "/status").contentType("application/json").content("{\"status\":\"CONFIRMED\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACCEPTED"));
        mvc.perform(patch(BASE + "/status").contentType("application/json").content("{\"status\":\"CONFIRMED\"}"))
                .andExpect(status().isConflict());
    }
    @Test
    void disputeAdminEndpointsRejectNonAdmins() throws Exception {
        for (String role : new String[]{"ORGANIZER", "VENDOR", "ATTENDEE"}) {
            actor(role, "user");
            mvc.perform(get("/api/v1/marketplace/admin/disputes")).andExpect(status().isForbidden());
            mvc.perform(post("/api/v1/marketplace/admin/disputes/SB-1/resolve").contentType("application/json").content("{\"outcome\":\"PAY_VENDOR\",\"note\":\"note\"}"))
                    .andExpect(status().isForbidden());
        }
    }
}
