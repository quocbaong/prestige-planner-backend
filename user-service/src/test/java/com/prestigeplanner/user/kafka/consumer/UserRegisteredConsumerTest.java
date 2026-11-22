package com.prestigeplanner.user.kafka.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.user.repository.AttendeeProfileRepository;
import com.prestigeplanner.user.repository.VendorProfileRepository;
import com.prestigeplanner.user.repository.UpgradeRequestRepository;
import com.prestigeplanner.user.repository.OrganizerProfileRepository;
import com.prestigeplanner.user.repository.UserInboxRepository;
import com.prestigeplanner.user.repository.UserProfileRepository;
import org.junit.jupiter.api.Test;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class UserRegisteredConsumerTest {
    @Test
    void ignoresNotificationCommandWithoutReadingUserPayload() throws Exception {
        UserInboxRepository inbox = mock(UserInboxRepository.class);
        UserProfileRepository users = mock(UserProfileRepository.class);
        OrganizerProfileRepository organizers = mock(OrganizerProfileRepository.class);
        AttendeeProfileRepository attendees = mock(AttendeeProfileRepository.class);
        var consumer = new UserRegisteredConsumer(inbox, users, organizers, attendees, mock(VendorProfileRepository.class), mock(UpgradeRequestRepository.class), new ObjectMapper());

        consumer.consume("""
                {"eventId":"00000000-0000-0000-0000-000000000001",
                 "eventType":"auth.otp.requested",
                 "payload":{"email":"user@example.test","otp":"123456"}}
                """);

        verifyNoInteractions(inbox, users, organizers, attendees);
    }
    @Test
    void statusEventsAreDeduplicatedAndUnknownStatusesIgnored() throws Exception {
        var inbox = mock(UserInboxRepository.class);
        var users = mock(UserProfileRepository.class);
        var consumer = new UserRegisteredConsumer(inbox, users, mock(OrganizerProfileRepository.class),
                mock(AttendeeProfileRepository.class), mock(VendorProfileRepository.class),
                mock(UpgradeRequestRepository.class), new ObjectMapper());
        var id = java.util.UUID.randomUUID();
        var lockedId = java.util.UUID.randomUUID();
        var activeId = java.util.UUID.randomUUID();
        var unknownId = java.util.UUID.randomUUID();
        org.mockito.Mockito.when(inbox.begin(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(true, false, true, true);
        String locked = statusEvent(lockedId, id, "LOCKED");
        consumer.consume(locked);
        consumer.consume(locked);
        consumer.consume(statusEvent(activeId, id, "ACTIVE"));
        consumer.consume(statusEvent(unknownId, id, "OTHER"));
        org.mockito.Mockito.verify(users).updateStatus(id, "LOCKED");
        org.mockito.Mockito.verify(users).updateStatus(id, "ACTIVE");
        org.mockito.Mockito.verifyNoMoreInteractions(users);
    }

    @Test
    void copiesApprovingRequestOnRoleChange() throws Exception {
        var inbox = mock(UserInboxRepository.class);
        var users = mock(UserProfileRepository.class);
        var organizers = mock(OrganizerProfileRepository.class);
        var vendors = mock(VendorProfileRepository.class);
        var upgrades = mock(UpgradeRequestRepository.class);
        var user = java.util.UUID.randomUUID();
        var request = com.prestigeplanner.user.entity.UpgradeRequest.builder().status("APPROVING").build();
        org.mockito.Mockito.when(inbox.begin(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        org.mockito.Mockito.when(upgrades.findFirstByUserIdAndTargetRoleAndStatusInOrderByReviewedAtDesc(user, "VENDOR", java.util.List.of("APPROVED", "APPROVING"))).thenReturn(java.util.Optional.of(request));
        var consumer = new UserRegisteredConsumer(inbox, users, organizers, mock(AttendeeProfileRepository.class), vendors, upgrades, new ObjectMapper());
        consumer.consume("{\"eventId\":\"" + java.util.UUID.randomUUID() + "\",\"eventType\":\"UserRoleChanged\",\"payload\":{\"userId\":\"" + user + "\",\"role\":\"VENDOR\"}}");
        org.mockito.Mockito.verify(vendors).copyApproved(user, request);
    }

    private static String statusEvent(java.util.UUID eventId, java.util.UUID userId, String status) {
        return "{\"eventId\":\"" + eventId + "\",\"eventType\":\"UserStatusChanged\",\"payload\":{\"userId\":\""
                + userId + "\",\"status\":\"" + status + "\"}}";
    }

    @Test
    void copiesApprovedFieldsWithoutErasingNulls() {
        var request = com.prestigeplanner.user.entity.UpgradeRequest.builder().legalName("Legal")
                .phone("Phone").address("Address").bankName("Bank").bankAccountNumber("123456")
                .bankAccountName("Owner").build();
        var organizer = com.prestigeplanner.user.entity.OrganizerProfile.builder().taxCode("tax").representative("rep").build();
        var vendor = com.prestigeplanner.user.entity.VendorProfile.builder().taxCode("tax").representative("rep").build();
        var organizers = mock(OrganizerProfileRepository.class, org.mockito.Mockito.CALLS_REAL_METHODS);
        var vendors = mock(VendorProfileRepository.class, org.mockito.Mockito.CALLS_REAL_METHODS);
        var id = java.util.UUID.randomUUID();
        org.mockito.Mockito.when(organizers.findByUserId(id)).thenReturn(java.util.Optional.of(organizer));
        org.mockito.Mockito.when(vendors.findByUserId(id)).thenReturn(java.util.Optional.of(vendor));
        organizers.copyApproved(id, request);
        vendors.copyApproved(id, request);
        org.assertj.core.api.Assertions.assertThat(organizer).extracting("companyName", "taxCode", "representative", "phone", "address", "bankName", "bankAccount", "bankOwner", "verified")
                .containsExactly("Legal", "tax", "rep", "Phone", "Address", "Bank", "123456", "Owner", true);
        org.assertj.core.api.Assertions.assertThat(vendor).extracting("businessName", "taxCode", "representative", "phone", "address", "bankName", "bankAccount", "bankOwner", "verified")
                .containsExactly("Legal", "tax", "rep", "Phone", "Address", "Bank", "123456", "Owner", true);
    }

    @Test
    void attendeeRoleClearsBothProfileVerifications() throws Exception {
        var inbox = mock(UserInboxRepository.class);
        var users = mock(UserProfileRepository.class);
        var organizers = mock(OrganizerProfileRepository.class);
        var attendees = mock(AttendeeProfileRepository.class);
        var vendors = mock(VendorProfileRepository.class);
        var upgrades = mock(UpgradeRequestRepository.class);
        org.mockito.Mockito.when(inbox.begin(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        var id = java.util.UUID.randomUUID();
        var consumer = new UserRegisteredConsumer(inbox, users, organizers, attendees, vendors, upgrades, new ObjectMapper());
        consumer.consume("{\"eventId\":\"" + java.util.UUID.randomUUID() + "\",\"eventType\":\"UserRoleChanged\",\"payload\":{\"userId\":\"" + id + "\",\"role\":\"ATTENDEE\"}}");
        org.mockito.Mockito.verify(users).updateRole(id, "ATTENDEE");
        org.mockito.Mockito.verify(organizers).clearVerification(id);
        org.mockito.Mockito.verify(vendors).clearVerification(id);
        verifyNoInteractions(attendees, upgrades);
    }
}
