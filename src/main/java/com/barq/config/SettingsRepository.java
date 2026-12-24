package com.barq.config;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

@Repository
public class SettingsRepository {

    public record Country(String code, Map<String, String> name, String currency, int currencyDecimals, String callingCode, String timezone) {}

    public record PaymentMethod(String key, Map<String, String> name, boolean online) {}

    private final JdbcTemplate jdbc;

    public SettingsRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Country activeCountry() {
        return jdbc.queryForObject(
            "SELECT c.* FROM countries c JOIN settings s ON s.value = c.code WHERE s.`key` = 'active_country'",
            (rs, i) -> new Country(rs.getString("code"), Map.of("en", rs.getString("name_en"), "ar", rs.getString("name_ar")),
                rs.getString("currency"), rs.getInt("currency_decimals"), rs.getString("calling_code"), rs.getString("timezone")));
    }

    public List<PaymentMethod> paymentMethods(String countryCode) {
        return jdbc.query(
            "SELECT m.* FROM payment_methods m JOIN country_payment_methods c ON c.method_key = m.`key` " +
            "WHERE c.country_code = ? AND m.enabled ORDER BY m.sort_order",
            (rs, i) -> new PaymentMethod(rs.getString("key"),
                Map.of("en", rs.getString("name_en"), "ar", rs.getString("name_ar")), rs.getBoolean("online")),
            countryCode);
    }

    public String value(String key) {
        return jdbc.queryForList("SELECT value FROM settings WHERE `key` = ?", String.class, key).stream().findFirst().orElse(null);
    }

    // The enabled rows of a configurable list: vehicle_types, parcel_categories or document_types.
    public List<Map<String, Object>> catalog(String table) {
        String extra = switch (table) {
            case "vehicle_types" -> ", passengers, parcels, max_parcel_size AS maxParcelSize";
            case "document_types" -> ", required";
            case "parcel_categories" -> "";
            default -> throw new IllegalArgumentException(table);
        };
        return jdbc.queryForList("SELECT `key`, name_en AS nameEn, name_ar AS nameAr" + extra + " FROM " + table +
            " WHERE enabled ORDER BY `key`");
    }

    public BigDecimal decimal(String key) {
        return new BigDecimal(jdbc.queryForObject("SELECT value FROM settings WHERE `key` = ?", String.class, key).trim());
    }

    public int intValue(String key, int fallback) {
        return jdbc.queryForList("SELECT value FROM settings WHERE `key` = ?", String.class, key).stream()
            .findFirst().map(v -> {
                try {
                    return Integer.parseInt(v.trim());
                } catch (NumberFormatException e) {
                    return fallback;
                }
            }).orElse(fallback);
    }
}
