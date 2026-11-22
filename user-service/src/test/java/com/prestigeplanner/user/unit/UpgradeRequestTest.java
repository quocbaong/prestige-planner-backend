package com.prestigeplanner.user.unit;

import com.prestigeplanner.user.dto.request.UpgradeRequestData;
import com.prestigeplanner.user.entity.*;
import com.prestigeplanner.user.kyc.UpgradeRequestValidator;
import com.prestigeplanner.user.notification.*;
import com.prestigeplanner.user.repository.*;
import com.prestigeplanner.user.service.impl.UpgradeRequestServiceImpl;
import com.prestigeplanner.user.storage.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.*;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class UpgradeRequestTest {
    private UpgradeRequestData data(String type, String tax, String rep, String bank, String number) {
        return new UpgradeRequestData("VENDOR", type, "Đặng Văn A", tax, rep, "123", "Hà Nội", null, null, "Bank", number, bank);
    }
    @Test void validatesNamesAndFormats() {
        assertDoesNotThrow(() -> UpgradeRequestValidator.validate(data("BUSINESS", "1234567890", "Owner", "DANG   VAN A", "123456")));
        assertDoesNotThrow(() -> UpgradeRequestValidator.validate(data("HOUSEHOLD", "1234567890-123", "Nguyễn B", "NGUYEN B", "123456")));
        assertDoesNotThrow(() -> UpgradeRequestValidator.validate(data("INDIVIDUAL", null, null, "dang van a", "123456")));
        assertThrows(ResponseStatusException.class, () -> UpgradeRequestValidator.validate(data("BUSINESS", null, "Owner", "Dang Van A", "123456")));
        assertThrows(ResponseStatusException.class, () -> UpgradeRequestValidator.validate(data("HOUSEHOLD", "1234567890", null, "Dang Van A", "123456")));
        assertThrows(ResponseStatusException.class, () -> UpgradeRequestValidator.validate(data("INDIVIDUAL", "1234567890", null, "Dang Van A", "123456")));
        assertThrows(ResponseStatusException.class, () -> UpgradeRequestValidator.validate(data("BUSINESS", "123456789", "Owner", "Dang Van A", "123456")));
        assertThrows(ResponseStatusException.class, () -> UpgradeRequestValidator.validate(data("BUSINESS", "1234567890", "Owner", "Owner", "123456")));
        assertThrows(ResponseStatusException.class, () -> UpgradeRequestValidator.validate(data("INDIVIDUAL", null, null, "Other", "123456")));
        assertThrows(ResponseStatusException.class, () -> UpgradeRequestValidator.validate(data("HOUSEHOLD", "1234567890", "Owner", "Other", "123456")));
        assertThrows(ResponseStatusException.class, () -> UpgradeRequestValidator.validate(data("INDIVIDUAL", null, null, "Dang Van A", "12345")));
    }
    @Test void withdrawalDeletesOnlyAfterCommitAndReviewedEditConflicts() {
        var repo = mock(UpgradeRequestRepository.class); var profiles = mock(UserProfileRepository.class);
        var storage = mock(KycDocumentStorage.class); var writer = mock(NotificationCommandWriter.class);
        UUID user = UUID.randomUUID(), id = UUID.randomUUID();
        var row = UpgradeRequest.builder().id(id).userId(user).status("PENDING").targetRole("VENDOR").documentKey("secret").build();
        var profile = new UserProfile(); profile.setEmail("a@example.com");
        when(repo.findById(id)).thenReturn(Optional.of(row)); when(repo.findOwnedForUpdate(id, user)).thenReturn(Optional.of(row)); when(profiles.find(user)).thenReturn(Optional.of(profile));
        when(repo.withdrawPending(eq(id), eq(user), any())).thenAnswer(i -> { verify(storage, never()).delete(anyString()); return 1; });
        var service = new UpgradeRequestServiceImpl(repo, profiles, storage, new KycDocumentValidator(), writer, new TestTransactions());
        service.withdraw(user, id); verify(storage).delete("secret");
        assertNotification(writer, NotificationCommandTypes.UPGRADE_WITHDRAWN, false, true, 1);
        row.setStatus("REJECTED");
        var ex = assertThrows(ResponseStatusException.class, () -> service.edit(user, id, data("INDIVIDUAL", null, null, "Dang Van A", "123456"), null));
        assertEquals(409, ex.getStatusCode().value());
    }
    @Test void duplicateAndLatest() {
        var repo = mock(UpgradeRequestRepository.class); var profiles = mock(UserProfileRepository.class);
        var service = new UpgradeRequestServiceImpl(repo, profiles, mock(KycDocumentStorage.class), new KycDocumentValidator(), mock(NotificationCommandWriter.class), new TestTransactions());
        UUID user = UUID.randomUUID();
        assertTrue(service.latest(user).isEmpty());
        when(repo.existsByUserIdAndStatusIn(user, java.util.List.of("PENDING", "APPROVING"))).thenReturn(true);
        var file = new MockMultipartFile("document", "x.pdf", "application/pdf", "%PDF-1.4".getBytes());
        assertEquals(409, assertThrows(ResponseStatusException.class, () -> service.submit(user, data("INDIVIDUAL", null, null, "Dang Van A", "123456"), file)).getStatusCode().value());
    }
    @Test void submitStoresDocumentWritesNotificationAndDoesNotExposeKey() throws Exception {
        var repo = mock(UpgradeRequestRepository.class); var profiles = mock(UserProfileRepository.class);
        var storage = new InMemoryKycDocumentStorage(); var writer = mock(NotificationCommandWriter.class);
        when(repo.saveAndFlush(any(UpgradeRequest.class))).thenAnswer(invocation -> invocation.getArgument(0));
        UUID user = UUID.randomUUID(); var profile = new UserProfile(); profile.setEmail("a@example.com");
        when(profiles.find(user)).thenReturn(Optional.of(profile));
        var service = new UpgradeRequestServiceImpl(repo, profiles, storage, new KycDocumentValidator(), writer, new TestTransactions());
        var file = new MockMultipartFile("document", "x.pdf", "application/pdf", "%PDF-1.4".getBytes());
        for (String priorStatus : List.of("REJECTED", "WITHDRAWN")) {
            when(repo.findFirstByUserIdOrderByCreatedAtDesc(user)).thenReturn(Optional.of(UpgradeRequest.builder().status(priorStatus).build()));
            var response = service.submit(user, data("INDIVIDUAL", null, null, "Dang Van A", "123456"), file);
            var captured = org.mockito.ArgumentCaptor.forClass(UpgradeRequest.class);
            verify(repo, atLeastOnce()).saveAndFlush(captured.capture());
            var saved = captured.getValue();
            try (var document = storage.open(saved.getDocumentKey())) { assertEquals(file.getSize(), document.length()); }
            assertFalse(new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules().writeValueAsString(response).contains("documentKey"));
        }
        assertNotification(writer, NotificationCommandTypes.UPGRADE_SUBMITTED, true, true, 2);
    }
    private void assertNotification(NotificationCommandWriter writer, String type, boolean applicant, boolean admins, int count) {
        var payload = org.mockito.ArgumentCaptor.forClass(NotificationCommandPayload.class);
        verify(writer, times(count)).append(eq(type), any(), payload.capture());
        payload.getAllValues().forEach(p -> { assertEquals(applicant, p.notifyApplicant()); assertEquals(admins, p.notifyAdmins()); });
    }
    @Test void editReplacesDocumentOnlyAfterCommit() throws Exception {
        var repo = mock(UpgradeRequestRepository.class, invocation -> invocation.getMethod().getName().equals("updatePendingFields") ? 1 : org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation));
        var profiles = mock(UserProfileRepository.class); var storage = new InMemoryKycDocumentStorage();
        var writer = mock(NotificationCommandWriter.class); UUID user = UUID.randomUUID(), id = UUID.randomUUID();
        storage.put("old", "%PDF-old".getBytes(), "application/pdf");
        var row = UpgradeRequest.builder().id(id).userId(user).status("PENDING").targetRole("VENDOR").documentKey("old").build();
        when(repo.findById(id)).thenReturn(Optional.of(row)); when(repo.findOwnedForUpdate(id, user)).thenReturn(Optional.of(row));
        when(profiles.find(user)).thenReturn(Optional.of(new UserProfile()));
        var transactions = new TestTransactions() {
            @Override protected void doCommit(DefaultTransactionStatus status) {
                try (var old = storage.open("old")) { assertTrue(old.length() > 0); }
                catch (java.io.IOException e) { throw new AssertionError(e); }
            }
        };
        var service = new UpgradeRequestServiceImpl(repo, profiles, storage, new KycDocumentValidator(), writer, transactions);
        var file = new MockMultipartFile("document", "new.pdf", "application/pdf", "%PDF-new".getBytes());
        service.edit(user, id, data("INDIVIDUAL", null, null, "Dang Van A", "123456"), file);
        assertNotEquals("old", row.getDocumentKey());
        try (var saved = storage.open(row.getDocumentKey())) { assertArrayEquals(file.getBytes(), saved.stream().readAllBytes()); }
        assertThrows(NoSuchElementException.class, () -> storage.open("old"));
        assertNotification(writer, NotificationCommandTypes.UPGRADE_UPDATED, false, true, 1);
    }
    @Test void guardedEditConflictAndBadSubmitFile() {
        var repo = mock(UpgradeRequestRepository.class); var profiles = mock(UserProfileRepository.class);
        var storage = mock(KycDocumentStorage.class); var writer = mock(NotificationCommandWriter.class);
        UUID user = UUID.randomUUID(), id = UUID.randomUUID();
        var row = UpgradeRequest.builder().id(id).userId(user).status("PENDING").documentKey("old").documentSize(1L).build();
        when(repo.findById(id)).thenReturn(Optional.of(row)); when(repo.findOwnedForUpdate(id, user)).thenReturn(Optional.of(row));
        var service = new UpgradeRequestServiceImpl(repo, profiles, storage, new KycDocumentValidator(), writer, new TestTransactions());
        var valid = data("INDIVIDUAL", null, null, "Dang Van A", "123456");
        var conflict = assertThrows(ResponseStatusException.class, () -> service.edit(user, id, valid, null));
        assertEquals(409, conflict.getStatusCode().value()); assertEquals("Hồ sơ đã được xử lý, không thể sửa", conflict.getReason());
        var badFile = new MockMultipartFile("document", "fake.pdf", "application/pdf", "not a PDF".getBytes());
        assertEquals(400, assertThrows(ResponseStatusException.class, () -> service.submit(user, valid, badFile)).getStatusCode().value());
        verifyNoInteractions(storage, writer);
    }
    @Test void controllerRejectsNonAttendeeAndLatestMayBeEmpty() {
        var service = mock(com.prestigeplanner.user.service.UpgradeRequestService.class);
        var controller = new com.prestigeplanner.user.controller.UpgradeRequestController(service);
        UUID user = UUID.randomUUID();
        var jwt = org.springframework.security.oauth2.jwt.Jwt.withTokenValue("token").header("alg", "none").subject(user.toString()).claim("role", "VENDOR").build();
        assertEquals(403, assertThrows(ResponseStatusException.class, () -> controller.latest(jwt)).getStatusCode().value());
        var attendee = org.springframework.security.oauth2.jwt.Jwt.withTokenValue("token").header("alg", "none").subject(user.toString()).claim("role", "ATTENDEE").build();
        when(service.latest(user)).thenReturn(Optional.empty());
        assertEquals(204, controller.latest(attendee).getStatusCode().value());
    }
    @Test void malformedMultipartJsonReturnsVietnameseMessage() throws Exception {
        var service = mock(com.prestigeplanner.user.service.UpgradeRequestService.class);
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders
                .standaloneSetup(new com.prestigeplanner.user.controller.UpgradeRequestController(service))
                .setCustomArgumentResolvers(new org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver())
                .setControllerAdvice(new com.prestigeplanner.user.exception.UserExceptionHandler()).build();
        var data = new MockMultipartFile("data", "", "application/json", "{".getBytes());
        var document = new MockMultipartFile("document", "x.pdf", "application/pdf", "%PDF-1.4".getBytes());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/v1/users/me/upgrade-requests").file(data).file(document))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isBadRequest())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.message").value("Hồ sơ hoặc tài liệu không hợp lệ"));
        verifyNoInteractions(service);
    }
    static class TestTransactions extends AbstractPlatformTransactionManager {
        protected Object doGetTransaction() { return new Object(); }
        protected void doBegin(Object tx, TransactionDefinition definition) {}
        protected void doCommit(DefaultTransactionStatus status) {}
        protected void doRollback(DefaultTransactionStatus status) {}
    }
}
