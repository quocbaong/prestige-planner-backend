package com.prestigeplanner.payment.client;

import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import java.time.Duration;

@Component
public class BookingUserClient {
    private final RestClient client;
    private final String token;
    public BookingUserClient(RestClient.Builder builder,
            @Value("${prestigeplanner.payment.user-service-url:http://localhost:8082}") String url,
            @Value("${prestigeplanner.payment.service-token:local-payment-token}") String token,
            @Value("${prestigeplanner.clients.connect-timeout-ms:1000}") long connect,
            @Value("${prestigeplanner.clients.read-timeout-ms:2000}") long read) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(connect));
        factory.setReadTimeout(Duration.ofMillis(read));
        this.client = builder.baseUrl(url).requestFactory(factory).build();
        this.token = token;
    }
    public record User(String fullName) { }
    public record Bank(String bankName, String accountNumber, String accountOwner) { }
    public String name(UUID id) {
        User user = client.get().uri("/internal/users/{id}", id).retrieve().body(User.class);
        return user == null ? null : user.fullName();
    }
    public Bank bank(UUID id) {
        Bank bank = client.get().uri("/internal/users/{id}/bank-account", id)
                .header("X-Service-Token", token).retrieve().body(Bank.class);
        if (bank == null || bank.bankName() == null || bank.accountNumber() == null || bank.accountOwner() == null
                || bank.bankName().isBlank() || bank.accountNumber().isBlank() || bank.accountOwner().isBlank())
            throw new IllegalStateException("Thông tin ngân hàng không đầy đủ");
        return bank;
    }
}
