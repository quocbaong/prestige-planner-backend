package com.prestigeplanner.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AuthServiceContextTest {
    @Test void refreshRotatesSessionAndLogoutRevokesAllSessions() throws Exception {
        AuthRepository repository=mock(AuthRepository.class); PasswordEncoder passwords=mock(PasswordEncoder.class);
        JwtKeyService jwt=mock(JwtKeyService.class); UUID userId=UUID.randomUUID();
        Credential c=new Credential(userId,"admin@example.com","hash","ADMIN",true,true);
        when(repository.validSession(anyString(),eq("old-refresh"))).thenReturn(Optional.of(userId));
        when(repository.byId(userId)).thenReturn(Optional.of(c)); when(jwt.accessToken(c,"Admin")).thenReturn("rsa-access");

        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/internal/users/"+userId,exchange->{
            byte[] body=("{\"id\":\""+userId+"\",\"email\":\"admin@example.com\",\"fullName\":\"Admin\",\"role\":\"ADMIN\",\"isVerified\":true}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type","application/json");exchange.sendResponseHeaders(200,body.length);
            exchange.getResponseBody().write(body);exchange.close();
        });
        server.start();
        try {
            var service=new AuthApplicationService(repository,passwords,jwt,mock(StringRedisTemplate.class),
                    mock(JavaMailSender.class),new ObjectMapper(),"http://127.0.0.1:"+server.getAddress().getPort(),604800,"no-reply@localhost");
            AuthResponse response=service.refresh("old-refresh"); service.logout(userId);
            assertThat(response.accessToken()).isEqualTo("rsa-access"); assertThat(response.user().fullName()).isEqualTo("Admin");
            verify(repository).revokeToken(anyString(),eq("old-refresh")); verify(repository).session(any(),eq(userId),anyString(),any()); verify(repository).revokeUser(userId);
        } finally { server.stop(0); }
    }
}
