package com.prestigeplanner.marketplace.unit;

import com.prestigeplanner.marketplace.controller.MarketplaceChatInternalController;
import com.prestigeplanner.marketplace.entity.ServiceProposal;
import com.prestigeplanner.marketplace.entity.ServiceRequest;
import com.prestigeplanner.marketplace.repository.ServiceBookingRepository;
import com.prestigeplanner.marketplace.repository.ServicePackageRepository;
import com.prestigeplanner.marketplace.repository.ServiceProposalRepository;
import com.prestigeplanner.marketplace.repository.ServiceRequestRepository;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** "Nhắn tin thương lượng" on a service request / proposal opens an RFP chat (2026-11-28). */
class RfpChatContextTest {
    private final ServiceRequestRepository requests = mock(ServiceRequestRepository.class);
    private final ServiceProposalRepository proposals = mock(ServiceProposalRepository.class);
    private final MarketplaceChatInternalController controller = new MarketplaceChatInternalController(
            mock(ServicePackageRepository.class), mock(ServiceBookingRepository.class), requests, proposals, "token");

    private void request(String status) {
        ServiceRequest r = new ServiceRequest();
        r.setId("req-1");
        r.setOrganizerId("org-1");
        r.setOrganizerName("Organizer");
        r.setTitle("Âm thanh ánh sáng");
        r.setEventId("event-1");
        r.setStatus(status);
        when(requests.findById("req-1")).thenReturn(Optional.of(r));
    }

    private void proposalFrom(String vendorId) {
        ServiceProposal p = new ServiceProposal();
        p.setRequestId("req-1");
        p.setVendorId(vendorId);
        p.setVendorName("Vendor A");
        when(proposals.findByRequestIdOrderByCreatedAtDesc("req-1")).thenReturn(List.of(p));
    }

    private Map<String, Object> verify(String requester, String role, String counterpart) {
        return controller.verify("token", "RFP", "req-1", requester, role, counterpart);
    }

    @Test
    void vendorOpensAChatOnAnOpenRequest() {
        request("OPEN");
        assertThat(verify("ven-1", "VENDOR", null)).containsEntry("organizerId", "org-1")
                .containsEntry("vendorId", "ven-1").containsEntry("title", "Âm thanh ánh sáng")
                .containsEntry("eventId", "event-1").containsEntry("contactUnlocked", false);
    }

    @Test
    void vendorWhoProposedKeepsTheChatAfterTheRequestCloses() {
        request("FULFILLED");
        proposalFrom("ven-1");
        assertThat(verify("ven-1", "VENDOR", null)).containsEntry("vendorId", "ven-1");
        assertThatThrownBy(() -> verify("ven-2", "VENDOR", null)).isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void organizerOpensAChatOnlyWithAVendorWhoProposed() {
        request("OPEN");
        proposalFrom("ven-1");
        assertThat(verify("org-1", "ORGANIZER", "ven-1")).containsEntry("organizerId", "org-1")
                .containsEntry("vendorId", "ven-1").containsEntry("vendorName", "Vendor A");
        assertThatThrownBy(() -> verify("org-1", "ORGANIZER", "ven-9")).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> verify("org-1", "ORGANIZER", null)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> verify("org-2", "ORGANIZER", "ven-1")).isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void theOwnerCannotPoseAsAVendorOnTheirOwnRequest() {
        request("OPEN");
        assertThatThrownBy(() -> verify("org-1", "VENDOR", null)).isInstanceOf(ResponseStatusException.class);
    }
}
