package com.prestigeplanner.payment.provider;

import org.springframework.stereotype.Service;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

@Service
public class PaymentProviderService {
    private final List<PaymentProvider> providers;
    public PaymentProviderService(List<PaymentProvider> providers) { this.providers = providers; }
    public PaymentAuthorization authorize(String provider, UUID registrationId, UUID userId, UUID eventId, UUID organizerId,
                                          BigDecimal amount, String description) {
        return providers.stream()
                .filter(p -> p.providerName().equalsIgnoreCase(provider == null ? "MOCK" : provider))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unsupported payment provider: " + provider))
                .authorize(registrationId, userId, eventId, organizerId, amount, description);
    }
}
