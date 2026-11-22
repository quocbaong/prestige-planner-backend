package com.prestigeplanner.user.unit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.user.client.AuthRoleClient;
import com.prestigeplanner.user.config.SecurityConfig;
import com.prestigeplanner.user.controller.AdminUpgradeRequestController;
import com.prestigeplanner.user.entity.UpgradeRequest;
import com.prestigeplanner.user.notification.NotificationCommandWriter;
import com.prestigeplanner.user.repository.UpgradeRequestRepository;
import com.prestigeplanner.user.repository.UserProfileRepository;
import com.prestigeplanner.user.service.AdminUpgradeRequestService;
import com.prestigeplanner.user.service.impl.AdminUpgradeRequestServiceImpl;
import com.prestigeplanner.user.storage.InMemoryKycDocumentStorage;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(AdminUpgradeRequestController.class)
@Import(SecurityConfig.class)
class AdminUpgradeRequestTest {
    @Autowired MockMvc mvc;
    @MockBean AdminUpgradeRequestService controllerService;
    @MockBean JwtDecoder decoder;
    static final String BASE = "/api/v1/admin/upgrade-requests";
    static final UUID ID = UUID.randomUUID();

    @Test void nonAdminCannotAccessAnyEndpoint() throws Exception {
        var user = jwt().authorities(new SimpleGrantedAuthority("ROLE_ATTENDEE"));
        mvc.perform(get(BASE).with(user)).andExpect(status().isForbidden());
        mvc.perform(get(BASE + "/" + ID).with(user)).andExpect(status().isForbidden());
        mvc.perform(get(BASE + "/" + ID + "/document").with(user)).andExpect(status().isForbidden());
        mvc.perform(post(BASE + "/" + ID + "/approve").with(user)).andExpect(status().isForbidden());
        mvc.perform(post(BASE + "/" + ID + "/reject").with(user)).andExpect(status().isForbidden());
        verifyNoInteractions(controllerService);
    }
    @Test void documentStreamsExactBytesAndHeaders() throws Exception {
        var storage = new InMemoryKycDocumentStorage();
        byte[] bytes = "%PDF-example".getBytes(StandardCharsets.UTF_8);
        storage.put("key", bytes, "application/pdf");
        when(controllerService.document(ID)).thenReturn(new AdminUpgradeRequestService.Document(storage.open("key"), "giấy phép.pdf"));
        mvc.perform(get(BASE + "/" + ID + "/document").with(jwt().authorities(new SimpleGrantedAuthority("ROLE_ADMIN"))))
                .andExpect(status().isOk()).andExpect(content().bytes(bytes))
                .andExpect(header().string("Content-Type", "application/pdf"))
                .andExpect(header().longValue("Content-Length", bytes.length))
                .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.containsString("filename*=UTF-8''")));
    }
    @Test void authClientForwardsRoleAndAuthorizationAndPropagatesRefusal() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var header = new AtomicReference<String>(); var body = new AtomicReference<String>();
        server.createContext("/api/v1/admin/users/" + ID + "/role", exchange -> {
            header.set(exchange.getRequestHeaders().getFirst("Authorization"));
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] response = "{\"message\":\"already granted\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(409, response.length); exchange.getResponseBody().write(response); exchange.close();
        });
        server.start();
        try {
            var client = new AuthRoleClient("http://127.0.0.1:" + server.getAddress().getPort(), new ObjectMapper());
            var error = assertThrows(ResponseStatusException.class, () -> client.grant(ID, "VENDOR", "Bearer original"));
            assertEquals(409, error.getStatusCode().value()); assertEquals("already granted", error.getReason());
            assertEquals("Bearer original", header.get()); assertEquals("VENDOR", new ObjectMapper().readTree(body.get()).get("role").asText());
        } finally { server.stop(0); }
    }
    @Test void refusalRevertsAndNonPendingAndBlankNoteConflict() {
        var repo = mock(UpgradeRequestRepository.class); var profiles = mock(UserProfileRepository.class);
        var auth = mock(AuthRoleClient.class); var writer = mock(NotificationCommandWriter.class);
        var service = new AdminUpgradeRequestServiceImpl(repo, profiles, new InMemoryKycDocumentStorage(), auth, writer, new UpgradeRequestTest.TestTransactions());
        UUID user = UUID.randomUUID(), admin = UUID.randomUUID();
        var row = UpgradeRequest.builder().id(ID).userId(user).targetRole("VENDOR").build();
        when(repo.beginApproval(eq(ID), eq(admin), any())).thenReturn(1, 0);
        when(repo.findById(ID)).thenReturn(Optional.of(row));
        when(repo.revertApprovingToPending(ID)).thenReturn(1);
        doThrow(new ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT, "refused")).when(auth).grant(user, "VENDOR", "Bearer token");
        var error = assertThrows(ResponseStatusException.class, () -> service.approve(ID, admin, "Bearer token"));
        assertEquals("refused", error.getReason()); verify(repo).revertApprovingToPending(ID); verifyNoInteractions(writer);
        assertEquals(409, assertThrows(ResponseStatusException.class, () -> service.approve(ID, admin, "Bearer token")).getStatusCode().value());
        assertEquals(409, assertThrows(ResponseStatusException.class, () -> service.reject(ID, admin, "reason")).getStatusCode().value());
        assertEquals(400, assertThrows(ResponseStatusException.class, () -> service.reject(ID, admin, "  ")).getStatusCode().value());
    }
    @Test void listFiltersAndSuccessfulReviewNotifiesApplicant() {
        var repo = mock(UpgradeRequestRepository.class); var profiles = mock(UserProfileRepository.class);
        var auth = mock(AuthRoleClient.class); var writer = mock(NotificationCommandWriter.class);
        var service = new AdminUpgradeRequestServiceImpl(repo, profiles, new InMemoryKycDocumentStorage(), auth, writer, new UpgradeRequestTest.TestTransactions());
        UUID user = UUID.randomUUID(), admin = UUID.randomUUID();
        var row = UpgradeRequest.builder().id(ID).userId(user).targetRole("VENDOR").status("APPROVED").build();
        var view = mock(UpgradeRequestRepository.AdminView.class);
        when(view.getRequest()).thenReturn(row); when(view.getEmail()).thenReturn("user@example.com"); when(view.getRole()).thenReturn("ATTENDEE");
        when(repo.findAdminViews(eq("PENDING"), any())).thenReturn(new org.springframework.data.domain.PageImpl<>(java.util.List.of(view)));
        var result = service.list("PENDING", 0, 20);
        assertEquals("user@example.com", result.content().get(0).userEmail());
        verify(repo).findAdminViews(eq("PENDING"), any());
        when(repo.beginApproval(eq(ID), eq(admin), any())).thenReturn(1);
        when(repo.finishApproval(ID)).thenReturn(1);
        when(repo.findById(ID)).thenReturn(Optional.of(row)); when(repo.findAdminView(ID)).thenReturn(Optional.of(view));
        when(profiles.find(user)).thenReturn(Optional.of(new com.prestigeplanner.user.entity.UserProfile()));
        service.approve(ID, admin, "Bearer token");
        var order = inOrder(auth, writer);
        order.verify(auth).grant(user, "VENDOR", "Bearer token");
        order.verify(writer).append(eq("upgrade.approved"), eq(ID), any());
        when(repo.rejectPending(eq(ID), eq(admin), eq("reason"), any())).thenReturn(1);
        service.reject(ID, admin, "reason");
        var payload = org.mockito.ArgumentCaptor.forClass(com.prestigeplanner.user.notification.NotificationCommandPayload.class);
        verify(writer).append(eq("upgrade.rejected"), eq(ID), payload.capture());
        assertEquals("reason", payload.getValue().adminNote());
    }
}
