package com.barq.admin;

import com.barq.common.ApiException;
import com.barq.config.SettingsRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// The questions an owner asks of the marketplace: when it is busy, how people pay, who earns, why trips end early, and
// what the commission comes to. Times are the active country's own.
@Service
public class InsightsService {

    private final JdbcTemplate jdbc;
    private final SettingsRepository settings;

    public InsightsService(JdbcTemplate jdbc, SettingsRepository settings) {
        this.jdbc = jdbc;
        this.settings = settings;
    }

    public Map<String, Object> insights(String from, String to) {
        LocalDate a, b;
        try {
            a = from == null || from.isBlank() ? LocalDate.now().minusDays(89) : LocalDate.parse(from);
            b = to == null || to.isBlank() ? LocalDate.now().plusDays(1) : LocalDate.parse(to).plusDays(1);
        } catch (DateTimeParseException e) {
            throw ApiException.invalid("Dates are yyyy-MM-dd");
        }
        var country = settings.activeCountry();
        String zone = country.timezone();
        String local = "CONVERT_TZ(%s, '+00:00', ?)";
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("currency", country.currency());
        out.put("timezone", zone);
        out.put("peakHours", jdbc.queryForList("SELECT WEEKDAY(" + local.formatted("created_at") + ") + 1 AS weekday, " +
            "HOUR(" + local.formatted("created_at") + ") AS hour, COUNT(*) AS trips FROM trips WHERE status = 'COMPLETED' " +
            "AND created_at >= ? AND created_at < ? GROUP BY weekday, hour ORDER BY weekday, hour", zone, zone, a, b));
        out.put("paymentMethods", jdbc.queryForList("SELECT t.payment_method AS method, COALESCE(m.name_en, t.payment_method) AS nameEn, " +
            "COALESCE(m.name_ar, t.payment_method) AS nameAr, COUNT(*) AS trips, COALESCE(SUM(t.fare), 0) AS amount " +
            "FROM trips t LEFT JOIN payment_methods m ON m.`key` = t.payment_method WHERE t.status = 'COMPLETED' AND t.currency = ? " +
            "AND t.created_at >= ? AND t.created_at < ? GROUP BY t.payment_method, m.name_en, m.name_ar ORDER BY amount DESC",
            country.currency(), a, b).stream().map(r -> {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("method", r.get("method"));
                row.put("name", Map.of("en", r.get("nameEn"), "ar", r.get("nameAr")));
                row.put("trips", r.get("trips"));
                row.put("amount", r.get("amount"));
                return row;
            }).toList());
        out.put("topDrivers", jdbc.queryForList("SELECT u.id, u.full_name AS fullName, COUNT(*) AS trips, SUM(t.fare) AS gross, " +
            "(SELECT ROUND(AVG(r.stars), 2) FROM ratings r WHERE r.ratee_id = u.id AND r.rater_role = 'CUSTOMER' AND NOT r.hidden) AS rating " +
            "FROM trips t JOIN users u ON u.id = t.driver_id WHERE t.status = 'COMPLETED' AND t.currency = ? " +
            "AND t.created_at >= ? AND t.created_at < ? GROUP BY u.id, u.full_name ORDER BY gross DESC LIMIT 10",
            country.currency(), a, b));
        out.put("cancellationReasons", cancellations(a, b));
        out.put("commissionByWeek", commissionByWeek(zone, country.currency(), a, b));
        return out;
    }

    // Commission per week from the ledger, net of reversals: the same entries and dates as the overview's commission revenue, so
    // the weekly figures add up to it. A week is Monday to Sunday in the country's time zone; the first one starts no earlier than
    // the requested range. `gross` is the fares of the trips completed in that week.
    private List<Map<String, Object>> commissionByWeek(String zone, String currency, LocalDate a, LocalDate b) {
        String week = "GREATEST(DATE_SUB(DATE(CONVERT_TZ(%s, '+00:00', ?)), INTERVAL WEEKDAY(CONVERT_TZ(%s, '+00:00', ?)) DAY), ?)";
        Map<String, Map<String, Object>> weeks = new java.util.TreeMap<>();
        jdbc.query("SELECT DATE_FORMAT(" + week.formatted("created_at", "created_at") + ", '%Y-%m-%d') AS weekStart, -SUM(amount) AS commission " +
            "FROM ledger_entries WHERE type IN ('COMMISSION','COMMISSION_REVERSAL') AND currency = ? AND created_at >= ? AND created_at < ? GROUP BY weekStart",
            (org.springframework.jdbc.core.RowCallbackHandler) rs -> {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("weekStart", rs.getString("weekStart"));
                row.put("commission", rs.getBigDecimal("commission"));
                row.put("gross", java.math.BigDecimal.ZERO);
                weeks.put(rs.getString("weekStart"), row);
            }, zone, zone, a, currency, a, b);
        jdbc.query("SELECT DATE_FORMAT(" + week.formatted("t.completed_at", "t.completed_at") + ", '%Y-%m-%d') AS weekStart, SUM(t.fare) AS gross " +
            "FROM trips t WHERE t.status = 'COMPLETED' AND t.currency = ? AND t.completed_at >= ? AND t.completed_at < ? GROUP BY weekStart",
            (org.springframework.jdbc.core.RowCallbackHandler) rs -> {
                Map<String, Object> row = weeks.computeIfAbsent(rs.getString("weekStart"), k -> {
                    Map<String, Object> r = new LinkedHashMap<>();
                    r.put("weekStart", k);
                    r.put("commission", java.math.BigDecimal.ZERO);
                    return r;
                });
                row.put("gross", rs.getBigDecimal("gross"));
            }, zone, zone, a, currency, a, b);
        return new java.util.ArrayList<>(weeks.values());
    }

    // Who cancelled and how far the trip had got; requests that never became a trip are counted apart.
    private List<Map<String, Object>> cancellations(LocalDate a, LocalDate b) {
        Map<String, Long> counts = new LinkedHashMap<>();
        jdbc.query("SELECT IF(t.cancelled_by = t.driver_id, 'DRIVER', 'CUSTOMER') AS who, " +
            "COALESCE((SELECT e.status FROM trip_events e WHERE e.trip_id = t.id AND e.status <> 'CANCELLED' ORDER BY e.id DESC LIMIT 1), 'DRIVER_ASSIGNED') AS stage, " +
            "COUNT(*) AS n FROM trips t WHERE t.status = 'CANCELLED' AND t.created_at >= ? AND t.created_at < ? GROUP BY who, stage",
            (org.springframework.jdbc.core.RowCallbackHandler) rs -> {
                String stage = rs.getString("stage");
                if (!List.of("DRIVER_ASSIGNED", "DRIVER_EN_ROUTE", "DRIVER_ARRIVED").contains(stage)) stage = "DRIVER_ARRIVED";
                counts.merge(rs.getString("who") + "_" + stage.substring("DRIVER_".length()), rs.getLong("n"), Long::sum);
            }, a, b);
        jdbc.query("SELECT status, COUNT(*) AS n FROM ride_requests WHERE status IN ('EXPIRED','CANCELLED') " +
            "AND created_at >= ? AND created_at < ? GROUP BY status", (org.springframework.jdbc.core.RowCallbackHandler) rs ->
                counts.put(rs.getString("status").equals("EXPIRED") ? "NO_DRIVER_FOUND" : "REQUEST_WITHDRAWN", rs.getLong("n")), a, b);
        return counts.entrySet().stream().sorted((x, y) -> Long.compare(y.getValue(), x.getValue()))
            .map(e -> Map.<String, Object>of("reason", e.getKey(), "count", e.getValue())).toList();
    }
}
