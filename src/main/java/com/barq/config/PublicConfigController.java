package com.barq.config;

import com.barq.payment.PaymentMethods;
import com.barq.geo.AddressSearch;
import com.barq.auth.telegram.TelegramClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

// What an app needs before anyone signs in. Also the health check.
@RestController
public class PublicConfigController {

    private final SettingsRepository settings;
    private final TelegramClient telegram;

    private final PaymentMethods payments;
    private final AddressSearch addresses;

    // Sign-in with a fixed code (see TelegramSignInService) needs no Telegram bot.
    @Value("${barq.sign-in.fixed-code-prefix:}")
    private String fixedPrefix;

    public PublicConfigController(SettingsRepository settings, TelegramClient telegram, PaymentMethods payments,
                                  AddressSearch addresses) {
        this.payments = payments;
        this.addresses = addresses;
        this.settings = settings;
        this.telegram = telegram;
    }

    @GetMapping("/api/public/config")
    public Map<String, Object> config() {
        var country = settings.activeCountry();
        return Map.of(
            "country", country,
            "services", Map.of("ride", "true".equals(settings.value("service_ride_enabled")),
                "parcel", "true".equals(settings.value("service_parcel_enabled"))),
            "vehicleTypes", settings.catalog("vehicle_types"),
            "parcelCategories", settings.catalog("parcel_categories"),
            "documentTypes", settings.catalog("document_types"),
            "languages", List.of(settings.value("languages").split(",")),
            "paymentMethods", payments.available(country.code()),
            "addressSearch", addresses.enabled(),
            "telegramSignIn", telegram.enabled() || !fixedPrefix.isBlank());
    }
}
