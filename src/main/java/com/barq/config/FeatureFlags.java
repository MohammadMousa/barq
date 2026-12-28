package com.barq.config;

import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// What this deployment has switched on. Business code asks here instead of reading settings keys.
@Component
public class FeatureFlags {

    public static final String BIDDING = "bidding", CASH_PAYMENT = "cash_payment", ONLINE_PAYMENT = "online_payment",
        SCHEDULED_RIDES = "scheduled_rides", MULTIPLE_STOPS = "multiple_stops";

    public static final List<String> ALL = List.of(BIDDING, CASH_PAYMENT, ONLINE_PAYMENT, SCHEDULED_RIDES, MULTIPLE_STOPS);

    // Features that are on when the row is missing: the ones version 1 already had.
    private static final List<String> DEFAULT_ON = List.of(BIDDING, CASH_PAYMENT, ONLINE_PAYMENT);

    private final SettingsRepository settings;

    public FeatureFlags(SettingsRepository settings) {
        this.settings = settings;
    }

    public boolean enabled(String flag) {
        String v = settings.value(key(flag));
        return v == null ? DEFAULT_ON.contains(flag) : v.equals("true");
    }

    public Map<String, Boolean> all() {
        Map<String, Boolean> out = new LinkedHashMap<>();
        for (String f : ALL) out.put(f, enabled(f));
        return out;
    }

    public static boolean isFlagKey(String settingsKey) {
        return settingsKey.startsWith("feature_") && ALL.contains(settingsKey.substring("feature_".length()));
    }

    public static String key(String flag) {
        return "feature_" + flag;
    }
}
