package com.prestigeplanner.user;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import java.util.UUID;

@Component
class UserRegisteredConsumer {
    private final JdbcTemplate jdbc; private final ObjectMapper json;
    UserRegisteredConsumer(JdbcTemplate jdbc,ObjectMapper json){this.jdbc=jdbc;this.json=json;}
    @KafkaListener(topics="${prestigeplanner.user.events-topic}")
    @Transactional public void consume(String payload) throws Exception {
        JsonNode envelope=json.readTree(payload); UUID eventId=UUID.fromString(envelope.get("eventId").asText()); String type=envelope.get("eventType").asText(); JsonNode e=envelope.get("payload");
        int inserted=jdbc.update("insert into user_inbox(event_id,event_type) values (?,?) on conflict(event_id) do nothing",eventId,type);
        if(inserted==0)return; UUID userId=UUID.fromString(e.get("userId").asText());
        if("UserRegistered".equals(type)){
            String role=e.get("role").asText();jdbc.update("insert into user_profiles(user_id,email,role,is_verified) values (?,?,?,?) on conflict(user_id) do nothing",userId,e.get("email").asText(),role,e.path("isVerified").asBoolean(false));
            if("ORGANIZER".equals(role))jdbc.update("insert into organizer_profiles(id,user_id,company_name) values (?,?,?) on conflict(user_id) do nothing",UUID.randomUUID(),userId,e.path("companyName").asText().isBlank()?e.path("fullName").asText():e.path("companyName").asText());
            else jdbc.update("insert into attendee_profiles(id,user_id,display_name) values (?,?,?) on conflict(user_id) do nothing",UUID.randomUUID(),userId,e.path("fullName").asText());
        } else if("UserVerificationChanged".equals(type)) jdbc.update("update user_profiles set is_verified=?,updated_at=now() where user_id=?",e.get("isVerified").asBoolean(),userId);
    }
}
