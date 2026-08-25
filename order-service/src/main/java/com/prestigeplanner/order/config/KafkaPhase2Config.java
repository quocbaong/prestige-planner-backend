package com.prestigeplanner.order.config;

import com.prestigeplanner.order.dto.request.*;
import com.prestigeplanner.order.dto.response.*;
import com.prestigeplanner.order.service.SampleOrderService;

import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.TopicPartition;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.kafka.ConcurrentKafkaListenerContainerFactoryConfigurer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;

@Configuration
@ConditionalOnProperty(name = "prestigeplanner.sample-flow.enabled", havingValue = "true")
public class KafkaPhase2Config {
    @Bean
    NewTopic orderCreatedTopic() {
        return TopicBuilder.name(SampleOrderService.TOPIC)
                .partitions(3)
                .replicas(1)
                .config("cleanup.policy", "delete")
                .build();
    }

    @Bean
    NewTopic orderCreatedDlqTopic() {
        return TopicBuilder.name("prestige-planner.order-created.events.v1.dlq")
                .partitions(3)
                .replicas(1)
                .build();
    }

    @Bean
    CommonErrorHandler sampleDlqErrorHandler(KafkaTemplate<String, String> kafkaTemplate) {
        var recoverer =
                new DeadLetterPublishingRecoverer(
                        kafkaTemplate,
                        (record, exception) ->
                                new TopicPartition(
                                        "prestige-planner.order-created.events.v1.dlq",
                                        record.partition()));
        var backOff = new ExponentialBackOffWithMaxRetries(2);
        backOff.setInitialInterval(1000L);
        backOff.setMultiplier(2.0);
        backOff.setMaxInterval(5000L);
        return new DefaultErrorHandler(recoverer, backOff);
    }

    @Bean
    ConcurrentKafkaListenerContainerFactory<Object, Object> kafkaListenerContainerFactory(
            ConcurrentKafkaListenerContainerFactoryConfigurer configurer,
            ConsumerFactory<Object, Object> consumerFactory) {
        var factory = new ConcurrentKafkaListenerContainerFactory<Object, Object>();
        configurer.configure(factory, consumerFactory);
        factory.getContainerProperties().setObservationEnabled(true);
        return factory;
    }

    @Bean
    SmartInitializingSingleton enableKafkaTemplateObservation(
            KafkaTemplate<String, String> kafkaTemplate) {
        return () -> kafkaTemplate.setObservationEnabled(true);
    }
}
