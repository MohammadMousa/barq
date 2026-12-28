package com.barq.config;

import com.barq.payment.PaymentMethods;
import com.barq.geo.Maps;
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
    private final Maps maps;
    private final FeatureFlags flags;

    // Sign-in with a fixed code (see TelegramSignInService) needs no Telegram bot.
    @Value("${barq.sign-in.fixed-code-prefix:}")
    private String fixedPrefix;

    public PublicConfigController(SettingsRepository settings, TelegramClient telegram, PaymentMethods payments,
                                  Maps maps, FeatureFlags flags) {
        this.flags = flags;
        this.payments = payments;
        this.maps = maps;
        this.settings = settings;
        this.telegram = telegram;
    }

    @GetMapping("/api/public/config")
    public Map<String, Object> config() {
        var country = settings.activeCountry();
        return Map.ofEntries(
            Map.entry("country", country),
            Map.entry("services", Map.of("ride", "true".equals(settings.value("service_ride_enabled")),
                "parcel", "true".equals(settings.value("service_parcel_enabled")))),
            Map.entry("vehicleTypes", settings.catalog("vehicle_types")),
            Map.entry("parcelCategories", settings.catalog("parcel_categories")),
            Map.entry("documentTypes", settings.catalog("document_types")),
            Map.entry("languages", List.of(settings.value("languages").split(","))),
            Map.entry("paymentMethods", payments.available(country.code())),
            Map.entry("features", flags.all()),
            Map.entry("maxStops", settings.intValue("max_stops", 3)),
            Map.entry("scheduling", Map.of("minLeadMinutes", settings.intValue("scheduled_min_lead_minutes", 30),
                "maxDays", settings.intValue("scheduled_max_days", 7))),
            Map.entry("addressSearch", maps.searchEnabled()),
            Map.entry("telegramSignIn", telegram.enabled() || !fixedPrefix.isBlank()));
    }
}
