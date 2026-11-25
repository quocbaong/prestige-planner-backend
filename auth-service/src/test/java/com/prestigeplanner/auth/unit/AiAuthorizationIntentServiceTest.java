package com.prestigeplanner.auth.unit;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.auth.repository.AiAuthorizationIntentRepository;
import com.prestigeplanner.auth.service.*;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
class AiAuthorizationIntentServiceTest {
    final AiAuthorizationIntentRepository repo=mock(AiAuthorizationIntentRepository.class);
    final AccountAccessCheckService access=mock(AccountAccessCheckService.class);
    final ObjectMapper json=new ObjectMapper().findAndRegisterModules();
    final AiAuthorizationIntentService service=new AiAuthorizationIntentService(repo,access,json);
    final UUID user=UUID.randomUUID(), id=UUID.randomUUID();
    final String[] hash=new String[1], response=new String[1]; final Instant[] expiry=new Instant[1];
    @Test void registrationCapsExpiryReplaysAndRejectsConflictsAndLockedAccount() throws Exception {
        when(access.check(user)).thenReturn(new AccountAccessCheckService.Result(true,null,Instant.now()));
        when(repo.byRun("run")).thenReturn(Optional.empty()).thenAnswer(i -> Optional.of(new AiAuthorizationIntentRepository.Intent(id,user,"chat-service",hash[0],expiry[0],null,1)));
        doAnswer(i -> {hash[0]=i.getArgument(7); expiry[0]=i.getArgument(8); return null;}).when(repo).insert(any(),any(),any(),any(),anyList(),any(),any(),any(),any());
        Instant now=Instant.now(), deadline=now.plusSeconds(500);
        var result=service.register(user,"chat-service","run","AI_CHAT",json.readTree("[]"),deadline);
        assertEquals(AiAuthorizationIntentService.SCOPES,result.allowedScopes());
        assertTrue(result.expiresAt().isBefore(deadline)); assertTrue(!result.expiresAt().isAfter(Instant.now().plusSeconds(120)));
        assertEquals(result,service.register(user,"chat-service","run","AI_CHAT",json.readTree("[]"),deadline));
        assertEquals(409,assertThrows(ResponseStatusException.class,()->service.register(user,"chat-service","run","AI_CHAT",json.readTree("[{\"id\":1}]"),deadline)).getStatusCode().value());
        assertEquals(400,assertThrows(ResponseStatusException.class,()->service.register(user,"chat-service","run","AI_CHAT",json.readTree("{}"),deadline)).getStatusCode().value());
        assertEquals(400,assertThrows(ResponseStatusException.class,()->service.register(user,"chat-service","run","AI_CHAT",null,deadline)).getStatusCode().value());
        when(access.check(user)).thenReturn(new AccountAccessCheckService.Result(false,"ACCOUNT_INACTIVE",now));
        assertEquals(403,assertThrows(ResponseStatusException.class,()->service.register(user,"chat-service","run","AI_CHAT",json.readTree("[]"),deadline)).getStatusCode().value());
    }
    @Test void introspectionChecksExpiryRevocationAndAccountSessions() {
        Instant future=Instant.now().plusSeconds(60);
        when(repo.byId(id)).thenReturn(Optional.of(new AiAuthorizationIntentRepository.Intent(id,user,"chat-service","hash",future,null,1)));
        when(access.check(user)).thenReturn(new AccountAccessCheckService.Result(true,null,Instant.now()),new AccountAccessCheckService.Result(false,"ACCOUNT_INACTIVE",Instant.now()),new AccountAccessCheckService.Result(false,"NO_ACTIVE_SESSION",Instant.now()));
        assertTrue(service.introspect(id).active()); assertFalse(service.introspect(id).active()); assertFalse(service.introspect(id).active());
        when(repo.byId(id)).thenReturn(Optional.of(new AiAuthorizationIntentRepository.Intent(id,user,"chat-service","hash",Instant.now().minusSeconds(1),null,1)));
        assertFalse(service.introspect(id).active());
        when(repo.byId(id)).thenReturn(Optional.of(new AiAuthorizationIntentRepository.Intent(id,user,"chat-service","hash",future,Instant.now(),2)));
        assertFalse(service.introspect(id).active()); assertEquals(2,service.introspect(id).accessVersion());
    }
    @Test void revokeBumpsOnceAndReplays() {
        Instant future=Instant.now().plusSeconds(60);
        when(repo.lockKey(any(),any(),any(),any())).thenAnswer(i -> new AiAuthorizationIntentRepository.RevokeKey(i.getArgument(2),response[0]));
        when(repo.lock(id)).thenReturn(Optional.of(new AiAuthorizationIntentRepository.Intent(id,user,"chat-service","hash",future,null,1)));
        when(repo.byId(id)).thenReturn(Optional.of(new AiAuthorizationIntentRepository.Intent(id,user,"chat-service","hash",future,Instant.now(),2)));
        doAnswer(i -> {response[0]=i.getArgument(2); return null;}).when(repo).saveResponse(any(),any(),any());
        var result=service.revoke(id,"chat-service","key","cancelled"); assertEquals(2,result.accessVersion());
        assertEquals(result,service.revoke(id,"chat-service","key","cancelled")); verify(repo,times(1)).revoke(eq(id),any(),any());
    }
}
