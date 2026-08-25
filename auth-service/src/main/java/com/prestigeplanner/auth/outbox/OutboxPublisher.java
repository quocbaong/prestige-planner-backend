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

    OutboxPublisher(
            JdbcTemplate jdbc,
            KafkaTemplate<String, String> kafka,
            @Value("${prestigeplanner.auth.events-topic}") String topic) {
        this.jdbc = jdbc;
        this.kafka = kafka;
        this.topic = topic;
    }

    @Scheduled(fixedDelayString = "${prestigeplanner.auth.outbox-delay-ms:1000}")
    void publish() {
        var events =
                jdbc.query(
                        "select event_id,aggregate_id,payload::text from auth_outbox where"
                                + " published_at is null order by occurred_at limit 50",
                        (rs, n) ->
                                new Object[] {
                                    rs.getObject(1, UUID.class),
                                    rs.getObject(2, UUID.class),
                                    rs.getString(3)
                                });
        for (Object[] event : events) {
            try {
                kafka.send(topic, event[1].toString(), event[2].toString()).get();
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
