package com.prestigeplanner.user.unit;

import com.prestigeplanner.user.client.*;
import com.prestigeplanner.user.config.SecurityConfig;
import com.prestigeplanner.user.controller.*;
import com.prestigeplanner.user.entity.*;
import com.prestigeplanner.user.notification.*;
import com.prestigeplanner.user.repository.*;
import com.prestigeplanner.user.service.RoleRevocationService;
import com.prestigeplanner.user.service.impl.RoleRevocationServiceImpl;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.*;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

@WebMvcTest({RoleRevocationController.class, AdminRoleRevocationController.class})
@Import(SecurityConfig.class)
class RoleRevocationTest {
    @Autowired MockMvc mvc;
    @MockBean RoleRevocationService controllerService;
    @MockBean JwtDecoder decoder;
    static final UUID ID=UUID.randomUUID(), USER=UUID.randomUUID(), ADMIN=UUID.randomUUID();
    static final String SELF="/api/v1/users/me/role-revocation-requests", BASE="/api/v1/admin/role-revocation-requests";
    @Test void accessIsRestricted() throws Exception {
        var attendee=jwt().jwt(j -> j.subject(USER.toString()).claim("role","ATTENDEE")).authorities(new SimpleGrantedAuthority("ROLE_ATTENDEE"));
        mvc.perform(post(SELF).with(attendee).contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"x\"}")).andExpect(status().isForbidden());
        mvc.perform(get(SELF+"/latest").with(attendee)).andExpect(status().isForbidden());
        mvc.perform(post(SELF+"/"+ID+"/withdraw").with(attendee)).andExpect(status().isForbidden());
        mvc.perform(get(BASE).with(attendee)).andExpect(status().isForbidden());
        mvc.perform(get(BASE+"/"+ID).with(attendee)).andExpect(status().isForbidden());
        mvc.perform(get(BASE+"/"+ID+"/obligations").with(attendee)).andExpect(status().isForbidden());
        mvc.perform(post(BASE+"/"+ID+"/approve").with(attendee)).andExpect(status().isForbidden());
        mvc.perform(post(BASE+"/"+ID+"/reject").with(attendee)).andExpect(status().isForbidden());
        verifyNoInteractions(controllerService);
    }
    @Test void serviceGuardsAndAuthRefusal() {
        var repo=mock(RoleRevocationRequestRepository.class); var profiles=mock(UserProfileRepository.class);
        var checks=mock(ObligationsClient.class); var auth=mock(AuthRoleClient.class); var writer=mock(NotificationCommandWriter.class);
        var svc=new RoleRevocationServiceImpl(repo,profiles,checks,auth,writer,new UpgradeRequestTest.TestTransactions());
        var row=RoleRevocationRequest.builder().id(ID).userId(USER).currentRole("VENDOR").status("PENDING").build();
        when(repo.findById(ID)).thenReturn(Optional.of(row));
        when(repo.existsByUserIdAndStatusIn(USER,List.of("PENDING", "APPROVING"))).thenReturn(true);
        assertEquals(409,assertThrows(ResponseStatusException.class,()->svc.submit(USER,"VENDOR","reason")).getStatusCode().value());
        assertEquals(400,assertThrows(ResponseStatusException.class,()->svc.submit(USER,"VENDOR"," ")).getStatusCode().value());
        assertEquals(400,assertThrows(ResponseStatusException.class,()->svc.reject(ID,ADMIN," ")).getStatusCode().value());
        when(checks.check(USER,"VENDOR")).thenReturn(new ObligationsClient.Result(false,List.of(com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode().put("code","UNREACHABLE"))),new ObligationsClient.Result(true,List.of()));
        assertThrows(RoleRevocationService.Blocked.class,()->svc.approve(ID,ADMIN,"Bearer admin"));
        when(repo.beginApproval(eq(ID),eq(ADMIN),any())).thenReturn(1);
        when(repo.revertApprovingToPending(ID)).thenReturn(1);
        doThrow(new ResponseStatusException(HttpStatus.CONFLICT,"refused")).when(auth).revoke(USER,"Bearer admin");
        assertEquals("refused",assertThrows(ResponseStatusException.class,()->svc.approve(ID,ADMIN,"Bearer admin")).getReason());
        verify(repo).revertApprovingToPending(ID); verifyNoInteractions(writer);
        when(repo.withdrawPending(eq(ID),eq(USER),any())).thenReturn(0);
        assertEquals(409,assertThrows(ResponseStatusException.class,()->svc.withdraw(USER,ID)).getStatusCode().value());
    }
    @Test void submitReturnsPersistenceTimestamps() {
        var repo=mock(RoleRevocationRequestRepository.class); var profiles=mock(UserProfileRepository.class);
        var svc=new RoleRevocationServiceImpl(repo,profiles,mock(ObligationsClient.class),mock(AuthRoleClient.class),
                mock(NotificationCommandWriter.class),new UpgradeRequestTest.TestTransactions());
        when(profiles.find(USER)).thenReturn(Optional.of(new UserProfile()));
        when(repo.saveAndFlush(any(RoleRevocationRequest.class))).thenAnswer(invocation -> {
            RoleRevocationRequest original=invocation.getArgument(0);
            var now=java.time.Instant.now();
            return RoleRevocationRequest.builder().id(original.getId()).userId(original.getUserId())
                    .currentRole(original.getCurrentRole()).reason(original.getReason()).status(original.getStatus())
                    .createdAt(now).updatedAt(now).build();
        });
        var response=svc.submit(USER,"VENDOR","reason");
        assertNotNull(response.createdAt());
        assertNotNull(response.updatedAt());
    }
    @Test void listSortsBothFilteredAndUnfilteredRequests() {
        var repo=mock(RoleRevocationRequestRepository.class);
        var svc=new RoleRevocationServiceImpl(repo,mock(UserProfileRepository.class),mock(ObligationsClient.class),
                mock(AuthRoleClient.class),mock(NotificationCommandWriter.class),new UpgradeRequestTest.TestTransactions());
        when(repo.findAll(any(Pageable.class))).thenReturn(Page.empty());
        when(repo.findByStatus(eq("PENDING"),any(Pageable.class))).thenReturn(Page.empty());
        svc.list(null,0,10);
        svc.list("PENDING",0,10);
        var pageable=org.mockito.ArgumentCaptor.forClass(Pageable.class);
        verify(repo).findAll(pageable.capture());
        verify(repo).findByStatus(eq("PENDING"),pageable.capture());
        pageable.getAllValues().forEach(p -> assertEquals(Sort.by("createdAt","id"),p.getSort()));
    }
    @Test void obligationSourcesAreAggregatedAndFailuresBlock() {
        var builder=RestClient.builder(); var server=MockRestServiceServer.bindTo(builder).build();
        var client=new ObligationsClient("http://event","et","http://payment","pt","http://market","mt",builder);
        server.expect(requestTo("http://event/api/v1/internal/events/obligations?organizerId="+USER)).andExpect(header("X-Service-Token","et"))
          .andRespond(withSuccess("{\"clear\":false,\"blockers\":[{\"source\":\"event-service\",\"code\":\"OPEN_EVENTS\"}]}",MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://payment/api/v1/internal/finance/obligations?organizerId="+USER)).andExpect(header("X-Service-Token","pt"))
          .andRespond(withSuccess("{\"clear\":false,\"blockers\":[{\"source\":\"payment-service\",\"code\":\"BALANCE\"}]}",MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://market/api/v1/internal/marketplace/obligations?userId="+USER+"&role=ORGANIZER")).andExpect(header("X-Service-Token","mt"))
          .andRespond(withServerError());
        var result=client.check(USER,"ORGANIZER"); server.verify();
        assertFalse(result.clear()); assertEquals(3,result.blockers().size());
        assertEquals("UNREACHABLE",result.blockers().get(2).path("code").asText());
    }
    @Test void successAndWithdrawalWriteCorrectCommands() {
        var repo=mock(RoleRevocationRequestRepository.class); var profiles=mock(UserProfileRepository.class);
        var checks=mock(ObligationsClient.class); var auth=mock(AuthRoleClient.class); var writer=mock(NotificationCommandWriter.class);
        var svc=new RoleRevocationServiceImpl(repo,profiles,checks,auth,writer,new UpgradeRequestTest.TestTransactions());
        var row=RoleRevocationRequest.builder().id(ID).userId(USER).currentRole("VENDOR").status("PENDING").build();
        when(repo.findById(ID)).thenReturn(Optional.of(row));
        when(profiles.find(USER)).thenReturn(Optional.of(new UserProfile()));
        when(checks.check(USER,"VENDOR")).thenReturn(new ObligationsClient.Result(true,List.of()));
        when(repo.beginApproval(eq(ID),eq(ADMIN),any())).thenReturn(1);
        when(repo.finishApproval(ID)).thenReturn(1);
        svc.approve(ID,ADMIN,"Bearer admin");
        var order=inOrder(auth,writer); order.verify(auth).revoke(USER,"Bearer admin");
        order.verify(writer).append(eq(NotificationCommandTypes.REVOCATION_APPROVED),eq(ID),any());
        when(repo.withdrawPending(eq(ID),eq(USER),any())).thenReturn(1,0);
        svc.withdraw(USER,ID);
        verify(writer).append(eq(NotificationCommandTypes.REVOCATION_WITHDRAWN),eq(ID),any());
        assertEquals(409,assertThrows(ResponseStatusException.class,()->svc.withdraw(USER,ID)).getStatusCode().value());
        when(repo.rejectPending(eq(ID),eq(ADMIN),eq("reason"),any())).thenReturn(1);
        svc.reject(ID,ADMIN," reason ");
        var payload=org.mockito.ArgumentCaptor.forClass(NotificationCommandPayload.class);
        verify(writer).append(eq(NotificationCommandTypes.REVOCATION_REJECTED),eq(ID),payload.capture());
        assertEquals("reason",payload.getValue().adminNote());
    }
    @Test void marketplaceBlockerForVendor() {
        var builder=RestClient.builder(); var server=MockRestServiceServer.bindTo(builder).build();
        var client=new ObligationsClient("http://event","et","http://payment","pt","http://market","mt",builder);
        server.expect(requestTo("http://payment/api/v1/internal/finance/obligations?userId="+USER+"&role=VENDOR"))
          .andExpect(header("X-Service-Token","pt"))
          .andRespond(withSuccess("{\"clear\":true,\"blockers\":[]}",MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://market/api/v1/internal/marketplace/obligations?userId="+USER+"&role=VENDOR"))
          .andRespond(withSuccess("{\"clear\":false,\"blockers\":[{\"source\":\"marketplace-service\",\"code\":\"OPEN_BOOKINGS\"}]}",MediaType.APPLICATION_JSON));
        var result=client.check(USER,"VENDOR"); server.verify();
        assertFalse(result.clear()); assertEquals("OPEN_BOOKINGS",result.blockers().get(0).path("code").asText());
    }
    @Test void vendorPaymentBalanceBlocksRevocation() {
        var builder=RestClient.builder(); var server=MockRestServiceServer.bindTo(builder).build();
        var client=new ObligationsClient("http://event","et","http://payment","pt","http://market","mt",builder);
        server.expect(requestTo("http://payment/api/v1/internal/finance/obligations?userId="+USER+"&role=VENDOR"))
          .andExpect(method(HttpMethod.GET)).andExpect(header("X-Service-Token","pt"))
          .andRespond(withSuccess("{\"clear\":false,\"blockers\":[{\"source\":\"payment-service\",\"code\":\"BALANCE\"}]}",MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://market/api/v1/internal/marketplace/obligations?userId="+USER+"&role=VENDOR"))
          .andExpect(header("X-Service-Token","mt"))
          .andRespond(withSuccess("{\"clear\":true,\"blockers\":[]}",MediaType.APPLICATION_JSON));
        var result=client.check(USER,"VENDOR"); server.verify();
        assertFalse(result.clear()); assertEquals(1,result.blockers().size());
        assertEquals("payment-service",result.blockers().get(0).path("source").asText());
        assertEquals("BALANCE",result.blockers().get(0).path("code").asText());
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"clear", "unreachable", "refused", "malformed"})
    void vendorPaymentMustBeReachableAndClear(String response) {
        var builder=RestClient.builder(); var server=MockRestServiceServer.bindTo(builder).build();
        var client=new ObligationsClient("http://event","et","http://payment","pt","http://market","mt",builder);
        var payment=server.expect(requestTo("http://payment/api/v1/internal/finance/obligations?userId="+USER+"&role=VENDOR"))
          .andExpect(header("X-Service-Token","pt"));
        switch (response) {
            case "unreachable" -> payment.andRespond(withException(new java.io.IOException("Connection refused")));
            case "refused" -> payment.andRespond(withServerError());
            case "malformed" -> payment.andRespond(withSuccess("{}",MediaType.APPLICATION_JSON));
            default -> payment.andRespond(withSuccess("{\"clear\":true,\"blockers\":[]}",MediaType.APPLICATION_JSON));
        }
        server.expect(requestTo("http://market/api/v1/internal/marketplace/obligations?userId="+USER+"&role=VENDOR"))
          .andRespond(withSuccess("{\"clear\":true,\"blockers\":[]}",MediaType.APPLICATION_JSON));
        var result=client.check(USER,"VENDOR"); server.verify();
        assertEquals("clear".equals(response),result.clear());
        if (!result.clear()) {
            assertEquals(1,result.blockers().size());
            assertEquals("payment-service",result.blockers().get(0).path("source").asText());
            assertEquals("UNREACHABLE",result.blockers().get(0).path("code").asText());
        }
    }
    @Test void authClientForwardsAuthorizationAndRefusal() {
        var builder=RestClient.builder(); var server=MockRestServiceServer.bindTo(builder).build();
        var client=new AuthRoleClient("http://auth",new com.fasterxml.jackson.databind.ObjectMapper(),builder);
        server.expect(requestTo("http://auth/api/v1/admin/users/"+USER+"/role/revoke"))
            .andExpect(method(HttpMethod.POST)).andExpect(header("Authorization","Bearer admin"))
            .andRespond(withStatus(HttpStatus.CONFLICT).contentType(MediaType.APPLICATION_JSON).body("{\"message\":\"refused\"}"));
        var ex=assertThrows(ResponseStatusException.class,()->client.revoke(USER,"Bearer admin"));
        assertEquals(409,ex.getStatusCode().value()); assertEquals("refused",ex.getReason()); server.verify();
    }
}
