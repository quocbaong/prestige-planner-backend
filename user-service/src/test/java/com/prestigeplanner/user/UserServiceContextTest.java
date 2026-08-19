package com.prestigeplanner.user;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.concurrent.atomic.AtomicInteger;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class UserServiceContextTest {
    @Test void duplicateUserRegisteredCreatesProfileOnlyOnce() throws Exception {
        JdbcTemplate jdbc=mock(JdbcTemplate.class); AtomicInteger inboxCalls=new AtomicInteger();
        when(jdbc.update(anyString(),any(Object[].class))).thenAnswer(i->i.getArgument(0,String.class).startsWith("insert into user_inbox") ? (inboxCalls.getAndIncrement()==0?1:0) : 1);
        var consumer=new UserRegisteredConsumer(jdbc,new ObjectMapper());
        String event="""
          {"eventId":"11111111-1111-1111-1111-111111111111","eventType":"UserRegistered","payload":{"userId":"22222222-2222-2222-2222-222222222222","email":"a@b.com","role":"ATTENDEE","fullName":"A","companyName":"","isVerified":false}}
          """;
        consumer.consume(event); consumer.consume(event);
        verify(jdbc,times(1)).update(argThat(sql->sql.startsWith("insert into user_profiles")),any(Object[].class));
        verify(jdbc,times(1)).update(argThat(sql->sql.startsWith("insert into attendee_profiles")),any(Object[].class));
    }
}
