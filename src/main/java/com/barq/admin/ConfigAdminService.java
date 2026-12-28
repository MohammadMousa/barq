package com.barq.admin;

import com.barq.audit.AuditService;
import com.barq.auth.SessionService;
import com.barq.auth.UserRepository;
import com.barq.common.ApiException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// The configuration an administrator may change. Every change is validated and audited.
@Service
public class ConfigAdminService {

    public record FareRule(BigDecimal baseFare, BigDecimal perKm, BigDecimal minimumFare, BigDecimal minRatio,
                           BigDecimal maxRatio, BigDecimal debtLimit) {}

    public record PaymentMethod(Boolean enabled, List<String> countries) {}

    // One entry of vehicle types, parcel categories or document types; each list uses the fields it has.
    public record Item(String nameEn, String nameAr, Boolean enabled, Boolean required, Boolean passengers,
                       Boolean parcels, String maxParcelSize) {}

    private final JdbcTemplate jdbc;
    private final AuditService audit;
    private final UserRepository users;
    private final BCryptPasswordEncoder encoder;

    public ConfigAdminService(JdbcTemplate jdbc, AuditService audit, UserRepository users, BCryptPasswordEncoder encoder) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.users = users;
        this.encoder = encoder;
    }

    public Map<String, Object> all() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("settings", jdbc.queryForList("SELECT `key`, value, description FROM settings ORDER BY `key`"));
        out.put("countries", jdbc.queryForList("SELECT code, name_en AS nameEn, name_ar AS nameAr, currency FROM countries ORDER BY code"));
        out.put("fareRules", jdbc.queryForList("SELECT country_code AS country, base_fare AS baseFare, per_km AS perKm, " +
            "minimum_fare AS minimumFare, min_ratio AS minRatio, max_ratio AS maxRatio, debt_limit AS debtLimit FROM fare_rules ORDER BY country_code"));
        var methods = jdbc.queryForList("SELECT `key`, name_en AS nameEn, name_ar AS nameAr, online, enabled FROM payment_methods ORDER BY sort_order");
        for (var m : methods)
            m.put("countries", jdbc.queryForList("SELECT country_code FROM country_payment_methods WHERE method_key = ?", String.class, m.get("key")));
        out.put("paymentMethods", methods);
        out.put("vehicleTypes", jdbc.queryForList("SELECT `key`, name_en AS nameEn, name_ar AS nameAr, passengers, parcels, " +
            "max_parcel_size AS maxParcelSize, enabled FROM vehicle_types ORDER BY `key`"));
        out.put("parcelCategories", jdbc.queryForList("SELECT `key`, name_en AS nameEn, name_ar AS nameAr, enabled FROM parcel_categories ORDER BY `key`"));
        out.put("documentTypes", jdbc.queryForList("SELECT `key`, name_en AS nameEn, name_ar AS nameAr, required, enabled FROM document_types ORDER BY `key`"));
        return out;
    }

    @Transactional
    public void saveSettings(long adminId, Map<String, String> values) {
        for (var e : values.entrySet()) {
            String key = e.getKey(), value = e.getValue() == null ? "" : e.getValue().trim();
            if (com.barq.config.FeatureFlags.isFlagKey(key)) {
                if (!value.equals("true") && !value.equals("false")) throw ApiException.invalid(key + " must be true or false");
            } else switch (key) {
                case "commission_rate" -> decimal(key, value, "0", "0.5");
                case "request_ttl_seconds" -> whole(key, value, 30, 3600);
                case "offer_ttl_seconds" -> whole(key, value, 10, 3600);
                case "search_radius_m" -> whole(key, value, 100, 100_000);
                case "location_stale_seconds" -> whole(key, value, 15, 3600);
                case "max_trip_km" -> whole(key, value, 1, 2000);
                case "session_cap" -> whole(key, value, 0, 1000);
                case "max_stops" -> whole(key, value, 1, 5);
                case "document_expiry_warn_days" -> whole(key, value, 1, 90);
                case "platform_name_en", "platform_name_ar" -> {
                    if (value.isBlank() || value.length() > 100) throw ApiException.invalid(key + " must be 1-100 characters");
                }
                case "support_contact" -> {
                    if (value.length() > 100) throw ApiException.invalid(key + " must be at most 100 characters");
                }
                case "scheduled_min_lead_minutes" -> whole(key, value, 1, 1440);
                case "scheduled_max_days" -> whole(key, value, 1, 60);
                case "scheduled_open_minutes" -> whole(key, value, 1, 240);
                case "scheduled_max_pending" -> whole(key, value, 1, 20);
                case "approaching_radius_m" -> whole(key, value, 50, 10_000);
                case "languages" -> {
                    if (!List.of("en,ar", "ar,en", "en", "ar").contains(value)) throw ApiException.invalid("languages: en, ar or both");
                }
                case "customer_cancel_until", "driver_cancel_until" -> {
                    if (!List.of("DRIVER_ASSIGNED", "DRIVER_EN_ROUTE", "DRIVER_ARRIVED", "NONE").contains(value))
                        throw ApiException.invalid(key + " is not a trip state");
                }
                case "service_ride_enabled", "service_parcel_enabled", "notify_telegram_enabled", "address_search_enabled" -> {
                    if (!value.equals("true") && !value.equals("false")) throw ApiException.invalid(key + " must be true or false");
                }
                case "active_country" -> {
                    if (jdbc.queryForList("SELECT 1 FROM fare_rules WHERE country_code = ?", value).isEmpty())
                        throw ApiException.invalid("active_country has no fare rules");
                }
                default -> throw ApiException.invalid("Unknown setting " + key);
            }
            String old = jdbc.queryForObject("SELECT value FROM settings WHERE `key` = ?", String.class, key);
            if (old.equals(value)) continue;
            // Money in flight is in the old currency.
            if (key.equals("active_country") && !jdbc.queryForList("SELECT 1 FROM trips WHERE active_driver IS NOT NULL " +
                    "UNION ALL SELECT 1 FROM ride_requests WHERE status = 'OPEN' AND expires_at > CURRENT_TIMESTAMP(3) LIMIT 1").isEmpty())
                throw new ApiException(409, "TRIPS_RUNNING", "Wait until no request or trip is running");
            jdbc.update("UPDATE settings SET value = ? WHERE `key` = ?", value, key);
            audit.record(adminId, "SETTING_CHANGED", AuditService.Subject.SETTING, null, null, null, key + ": " + old + " -> " + value);
        }
    }

    private static void whole(String key, String value, int min, int max) {
        try {
            int n = Integer.parseInt(value);
            if (n >= min && n <= max) return;
        } catch (NumberFormatException ignored) { }
        throw ApiException.invalid(key + " must be a whole number from " + min + " to " + max);
    }

    private static void decimal(String key, String value, String min, String max) {
        try {
            BigDecimal n = new BigDecimal(value);
            if (n.compareTo(new BigDecimal(min)) >= 0 && n.compareTo(new BigDecimal(max)) <= 0 && n.scale() <= 4) return;
        } catch (NumberFormatException ignored) { }
        throw ApiException.invalid(key + " must be from " + min + " to " + max);
    }

    @Transactional
    public void saveFareRule(long adminId, String country, FareRule r) {
        for (BigDecimal n : new BigDecimal[]{r.baseFare(), r.perKm(), r.minimumFare(), r.minRatio(), r.maxRatio(), r.debtLimit()})
            if (n == null || n.signum() < 0 || n.compareTo(new BigDecimal("1000000")) > 0)
                throw ApiException.invalid("All fare values are required and must not be negative");
        if (r.minimumFare().signum() == 0 || r.minRatio().compareTo(BigDecimal.ONE) > 0 || r.maxRatio().compareTo(BigDecimal.ONE) < 0
            || r.maxRatio().compareTo(new BigDecimal("99")) > 0)
            throw ApiException.invalid("minimumFare must be positive, minRatio at most 1, maxRatio from 1 to 99");
        if (jdbc.update("UPDATE fare_rules SET base_fare = ?, per_km = ?, minimum_fare = ?, min_ratio = ?, max_ratio = ?, debt_limit = ? " +
            "WHERE country_code = ?", r.baseFare(), r.perKm(), r.minimumFare(), r.minRatio(), r.maxRatio(), r.debtLimit(), country) == 0)
            throw new ApiException(404, "NOT_FOUND", "No such country");
        audit.record(adminId, "FARE_RULE_CHANGED", AuditService.Subject.SETTING, null, null, null, country + ": " + r);
    }

    @Transactional
    public void savePaymentMethod(long adminId, String key, PaymentMethod body) {
        if (body.enabled() == null || body.countries() == null) throw ApiException.invalid("enabled and countries are required");
        var countries = jdbc.queryForList("SELECT code FROM countries", String.class);
        if (!countries.containsAll(body.countries())) throw ApiException.invalid("Unknown country");
        if (key.equals("cash") && (!body.enabled() || !body.countries().containsAll(countries)))
            throw ApiException.invalid("Cash is always available");
        if (jdbc.update("UPDATE payment_methods SET enabled = ? WHERE `key` = ?", body.enabled(), key) == 0)
            throw new ApiException(404, "NOT_FOUND", "No such payment method");
        jdbc.update("DELETE FROM country_payment_methods WHERE method_key = ?", key);
        for (String c : body.countries().stream().distinct().toList())
            jdbc.update("INSERT INTO country_payment_methods (country_code, method_key) VALUES (?,?)", c, key);
        audit.record(adminId, "PAYMENT_METHOD_CHANGED", AuditService.Subject.SETTING, null, null, null, key + ": " + body);
    }

    // Entries are switched off, never deleted: past requests and documents refer to them.
    @Transactional
    public void saveItem(long adminId, String list, String key, Item item) {
        if (!key.matches("[A-Z][A-Z0-9_]{1,19}")) throw ApiException.invalid("key: 2-20 capital letters, digits or _");
        String en = name(item.nameEn()), ar = name(item.nameAr());
        boolean enabled = !Boolean.FALSE.equals(item.enabled());
        switch (list) {
            case "vehicle-types" -> {
                if (item.maxParcelSize() == null || !List.of("SMALL", "MEDIUM", "LARGE").contains(item.maxParcelSize()))
                    throw ApiException.invalid("maxParcelSize must be SMALL, MEDIUM or LARGE");
                jdbc.update("INSERT INTO vehicle_types (`key`, name_en, name_ar, passengers, parcels, max_parcel_size, enabled) VALUES (?,?,?,?,?,?,?) " +
                    "ON DUPLICATE KEY UPDATE name_en = VALUES(name_en), name_ar = VALUES(name_ar), passengers = VALUES(passengers), " +
                    "parcels = VALUES(parcels), max_parcel_size = VALUES(max_parcel_size), enabled = VALUES(enabled)",
                    key, en, ar, Boolean.TRUE.equals(item.passengers()), Boolean.TRUE.equals(item.parcels()), item.maxParcelSize(), enabled);
            }
            case "parcel-categories" -> jdbc.update("INSERT INTO parcel_categories (`key`, name_en, name_ar, enabled) VALUES (?,?,?,?) " +
                "ON DUPLICATE KEY UPDATE name_en = VALUES(name_en), name_ar = VALUES(name_ar), enabled = VALUES(enabled)", key, en, ar, enabled);
            case "document-types" -> jdbc.update("INSERT INTO document_types (`key`, name_en, name_ar, required, enabled) VALUES (?,?,?,?,?) " +
                "ON DUPLICATE KEY UPDATE name_en = VALUES(name_en), name_ar = VALUES(name_ar), required = VALUES(required), enabled = VALUES(enabled)",
                key, en, ar, Boolean.TRUE.equals(item.required()), enabled);
            default -> throw new ApiException(404, "NOT_FOUND", "No such list");
        }
        audit.record(adminId, "CONFIG_CHANGED", AuditService.Subject.SETTING, null, null, null, list + " " + key + ": " + item);
    }

    private static String name(String s) {
        if (s == null || s.isBlank() || s.trim().length() > 100) throw ApiException.invalid("Both names are required (max 100)");
        return s.trim();
    }

    // Ends the administrator's other sessions.
    @Transactional
    public void changePassword(SessionService.Session session, String current, String next) {
        var user = users.get(session.userId());
        if (current == null || !encoder.matches(current, user.passwordHash()))
            throw new ApiException(400, "WRONG_PASSWORD", "The current password is not right");
        if (next == null || next.length() < 8 || next.length() > 72) throw ApiException.invalid("The new password must be 8-72 characters");
        jdbc.update("UPDATE users SET password_hash = ? WHERE id = ?", encoder.encode(next), user.id());
        jdbc.update("DELETE FROM sessions WHERE user_id = ? AND token_hash <> ?", user.id(), session.tokenHash());
        audit.record(user.id(), "PASSWORD_CHANGED", null);
    }
}
