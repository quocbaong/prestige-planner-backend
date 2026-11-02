package com.prestigeplanner.payment.provider;

import org.springframework.stereotype.Service;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

@Service
public class PaymentProviderService {
    private final List<PaymentProvider> providers;
    public PaymentProviderService(List<PaymentProvider> providers) { this.providers = providers; }

    /**
     * The lookup single-sourced so that the webhook and the authorisation path cannot disagree about
     * which names exist. The webhook needs the provider itself, not an authorisation, because verification
     * is the gateway's own rule.
     */
    public PaymentProvider require(String provider) {
        // No fallback to the sandbox: a caller that forgets to name a provider is a caller whose money
        // would otherwise move through a gateway that does not exist. Name it, or get a 400.
        return providers.stream()
                .filter(p -> p.providerName().equalsIgnoreCase(provider))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unsupported payment provider: " + provider));
    }

    public PaymentAuthorization authorize(String provider, UUID registrationId, UUID userId, UUID eventId, UUID organizerId,
                                          BigDecimal amount, String description) {
        return require(provider).authorize(registrationId, userId, eventId, organizerId, amount, description);
    }

    public PaymentAuthorization authorize(String provider, UUID registrationId, UUID userId, UUID eventId, UUID organizerId,
                                          BigDecimal amount, String description, String providerOrderCode) {
        return require(provider).authorize(registrationId, userId, eventId, organizerId, amount, description,
                providerOrderCode);
    }
}
