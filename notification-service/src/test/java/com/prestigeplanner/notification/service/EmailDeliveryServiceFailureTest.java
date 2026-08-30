package com.prestigeplanner.notification.service;

import com.prestigeplanner.notification.entity.EmailDelivery;
import com.prestigeplanner.notification.repository.EmailDeliveryRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.util.ReflectionTestUtils;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;

import java.util.Optional;
import java.util.UUID;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class EmailDeliveryServiceFailureTest {
    @Mock EmailDeliveryRepository deliveries;
    @Mock org.springframework.context.ApplicationEventPublisher events;
    @Mock JavaMailSender mail;
    @Mock EmailTemplateService templates;
    @InjectMocks EmailDeliveryService service;

    @Test
    void smtpFailureIsRecordedAndDoesNotEscapePostCommitWorker() {
        UUID id = UUID.randomUUID();
        var delivery = EmailDelivery.builder().id(id).toAddress("test@example.test")
                .subject("subject").template("verification").payload(java.util.Map.of())
                .status("PENDING").attempts(0).build();
        when(deliveries.findById(id)).thenReturn(Optional.of(delivery));
        when(mail.createMimeMessage()).thenThrow(new IllegalStateException("mail server unavailable"));

        assertThatCode(() -> service.send(id)).doesNotThrowAnyException();

        verify(deliveries).save(argThat(saved -> "FAILED".equals(saved.getStatus()) && saved.getAttempts() == 1));
    }

    @Test
    void failedDeliveryCanBeRetriedAndMovesToSent() {
        UUID id = UUID.randomUUID();
        var delivery = EmailDelivery.builder().id(id).toAddress("test@example.test")
                .subject("subject").template("verification").payload(java.util.Map.of("code", "123456"))
                .status("PENDING").attempts(0).build();
        when(deliveries.findById(id)).thenReturn(Optional.of(delivery));
        MimeMessage message = new MimeMessage(Session.getInstance(new Properties()));
        when(mail.createMimeMessage()).thenThrow(new IllegalStateException("temporary SMTP outage"))
                .thenReturn(message);
        when(templates.render(eq("verification"), anyMap())).thenReturn("<p>123456</p>");
        ReflectionTestUtils.setField(service, "from", "no-reply@example.test");

        service.send(id);
        assertThat(delivery.getStatus()).isEqualTo("FAILED");
        assertThat(delivery.getAttempts()).isEqualTo(1);

        service.send(id);
        assertThat(delivery.getStatus()).isEqualTo("SENT");
        assertThat(delivery.getAttempts()).isEqualTo(2);
        verify(mail).send(message);
        verify(deliveries, times(2)).save(delivery);
    }
}
