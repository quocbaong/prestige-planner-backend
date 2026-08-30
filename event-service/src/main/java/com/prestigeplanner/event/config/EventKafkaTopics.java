package com.prestigeplanner.event.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

@Configuration
@ConditionalOnProperty(name = "prestigeplanner.kafka.provision-topics", havingValue = "true")
public class EventKafkaTopics {
    @Bean
    NewTopic eventDomainTopic(
            @Value("${prestigeplanner.event.events-topic}") String name,
            @Value("${prestigeplanner.kafka.partitions:3}") int partitions,
            @Value("${prestigeplanner.kafka.replication-factor:1}") int replicas) {
        return topic(name, partitions, replicas);
    }

    @Bean
    NewTopic eventDomainDeadLetterTopic(
            @Value("${prestigeplanner.event.events-topic}") String name,
            @Value("${prestigeplanner.kafka.partitions:3}") int partitions,
            @Value("${prestigeplanner.kafka.replication-factor:1}") int replicas) {
        return topic(name + ".dlq", partitions, replicas);
    }

    @Bean
    NewTopic analyticsEventsTopic(
            @Value("${prestigeplanner.event.metrics-topic}") String name,
            @Value("${prestigeplanner.kafka.partitions:3}") int partitions,
            @Value("${prestigeplanner.kafka.replication-factor:1}") int replicas) {
        return topic(name, partitions, replicas);
    }

    @Bean
    NewTopic analyticsEventsDeadLetterTopic(
            @Value("${prestigeplanner.event.metrics-topic}") String name,
            @Value("${prestigeplanner.kafka.partitions:3}") int partitions,
            @Value("${prestigeplanner.kafka.replication-factor:1}") int replicas) {
        return topic(name + ".dlq", partitions, replicas);
    }

    private static NewTopic topic(String name, int partitions, int replicas) {
        return TopicBuilder.name(name).partitions(partitions).replicas(replicas).build();
    }
}
