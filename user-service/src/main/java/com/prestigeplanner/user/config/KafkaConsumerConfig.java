package com.prestigeplanner.user.config;

import org.apache.kafka.common.TopicPartition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;

@Configuration
class KafkaConsumerConfig {
    @Bean
    CommonErrorHandler identityEventsErrorHandler(KafkaTemplate<String, String> kafka) {
        DeadLetterPublishingRecoverer recoverer =
                new DeadLetterPublishingRecoverer(
                        kafka,
                        (record, error) ->
                                new TopicPartition(record.topic() + ".dlq", record.partition()));
        ExponentialBackOff backoff = new ExponentialBackOff(250, 2.0);
        backoff.setMaxInterval(2_000);
        backoff.setMaxElapsedTime(4_000);
        return new DefaultErrorHandler(recoverer, backoff);
    }
}
