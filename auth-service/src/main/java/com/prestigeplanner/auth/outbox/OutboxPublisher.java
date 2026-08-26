package com.prestigeplanner.auth.outbox;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
class OutboxPublisher {
    private final JdbcTemplate jdbc;
    private final KafkaTemplate<String, String> kafka;
    private final String topic;
    private final String notificationCommandsTopic;

    OutboxPublisher(
            JdbcTemplate jdbc,
            KafkaTemplate<String, String> kafka,
            @Value("${prestigeplanner.auth.events-topic}") String topic,
            @Value("${prestigeplanner.auth.notification-commands-topic:prestige.notification.commands.v1}") String notificationCommandsTopic) {
        this.jdbc = jdbc;
        this.kafka = kafka;
        this.topic = topic;
        this.notificationCommandsTopic = notificationCommandsTopic;
    }

    @Scheduled(fixedDelayString = "${prestigeplanner.auth.outbox-delay-ms:1000}")
    void publish() {
        var events =
                jdbc.query(
                        "select event_id,event_type,aggregate_id,payload::text from auth_outbox where"
                                + " published_at is null order by occurred_at limit 50",
                        (rs, n) ->
                                new Object[] {
                                    rs.getObject(1, UUID.class),
                                    rs.getString(2),
                                    rs.getObject(3, UUID.class),
                                    rs.getString(4)
                                });
        for (Object[] event : events) {
            try {
                if ("auth.otp.requested".equals(event[1])) {
                    kafka.send(notificationCommandsTopic, event[2].toString(), event[3].toString()).get();
                } else {
                    kafka.send(topic, event[2].toString(), event[3].toString()).get();
                }
                jdbc.update(
                        "update auth_outbox set published_at=now(),attempts=attempts+1 where"
                                + " event_id=?",
                        event[0]);
            } catch (Exception e) {
                jdbc.update(
                        "update auth_outbox set attempts=attempts+1,last_error=? where event_id=?",
                        e.getMessage(),
                        event[0]);
            }
        }
    }
}
