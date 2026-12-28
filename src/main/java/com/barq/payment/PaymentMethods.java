package com.barq.payment;

import com.barq.config.FeatureFlags;
import com.barq.config.SettingsRepository;
import org.springframework.stereotype.Component;

import java.util.List;

// The methods a customer can really use now: switched on for the country, and with an account configured if online.
@Component
public class PaymentMethods {

    private final SettingsRepository settings;
    private final List<PaymentProvider> providers;
    private final FeatureFlags flags;

    public PaymentMethods(SettingsRepository settings, List<PaymentProvider> providers, FeatureFlags flags) {
        this.flags = flags;
        this.settings = settings;
        this.providers = providers;
    }

    public List<SettingsRepository.PaymentMethod> available(String countryCode) {
        return settings.paymentMethods(countryCode).stream()
            .filter(m -> flags.enabled(m.online() ? FeatureFlags.ONLINE_PAYMENT : FeatureFlags.CASH_PAYMENT))
            .filter(m -> !m.online() || providers.stream().anyMatch(p -> p.key().equals(m.key()) && p.configured()))
            .toList();
    }

    public boolean available(String countryCode, String key) {
        return available(countryCode).stream().anyMatch(m -> m.key().equals(key));
    }

    public PaymentProvider provider(String key) {
        return providers.stream().filter(p -> p.key().equals(key)).findFirst()
            .orElseThrow(() -> new IllegalStateException("No provider " + key));
    }
}
