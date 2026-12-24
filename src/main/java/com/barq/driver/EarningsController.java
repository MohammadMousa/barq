package com.barq.driver;

import com.barq.auth.Role;
import com.barq.auth.SessionService;
import com.barq.common.ApiException;
import com.barq.config.SettingsRepository;
import com.barq.ledger.LedgerService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

// What a driver earned: the fare less the commission of completed trips, by server day, split into cash and online.
@RestController
@RequestMapping("/api/driver")
public class EarningsController {

    private final JdbcTemplate jdbc;
    private final SessionService sessions;
    private final SettingsRepository settings;
    private final LedgerService ledger;

    public EarningsController(JdbcTemplate jdbc, SessionService sessions, SettingsRepository settings, LedgerService ledger) {
        this.jdbc = jdbc;
        this.sessions = sessions;
        this.settings = settings;
        this.ledger = ledger;
    }

    @GetMapping("/earnings")
    public Map<String, Object> earnings(@RequestHeader(value = "Authorization", required = false) String auth,
                                        @RequestParam(defaultValue = "week") String range) {
        long driverId = sessions.require(auth, Role.DRIVER).userId();
        int span = switch (range) {
            case "week" -> 7;
            case "month" -> 30;
            default -> throw ApiException.invalid("range is week or month");
        };
        var country = settings.activeCountry();
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        Map<LocalDate, Map<String, Object>> byDay = new TreeMap<>();
        for (int i = 29; i >= 0; i--) {
            Map<String, Object> day = new LinkedHashMap<>();
            day.put("date", today.minusDays(i).toString());
            day.put("trips", 0);
            day.put("earnings", BigDecimal.ZERO);
            day.put("cash", BigDecimal.ZERO);
            day.put("online", BigDecimal.ZERO);
            byDay.put(today.minusDays(i), day);
        }
        jdbc.query("SELECT DATE(completed_at) AS day, COUNT(*) AS trips, " +
            "COALESCE(SUM(IF(payment_method = 'cash', fare - commission_amount, 0)), 0) AS cash, " +
            "COALESCE(SUM(IF(payment_method = 'cash', 0, fare - commission_amount)), 0) AS online " +
            "FROM trips WHERE driver_id = ? AND status = 'COMPLETED' AND currency = ? AND completed_at >= ? " +
            "GROUP BY DATE(completed_at)", (org.springframework.jdbc.core.RowCallbackHandler) rs -> {
                var day = byDay.get(rs.getDate("day").toLocalDate());
                if (day == null) return;
                BigDecimal cash = rs.getBigDecimal("cash"), online = rs.getBigDecimal("online");
                day.put("trips", rs.getInt("trips"));
                day.put("cash", cash);
                day.put("online", online);
                day.put("earnings", cash.add(online));
            }, driverId, country.currency(), today.minusDays(29));
        List<Map<String, Object>> all = new ArrayList<>(byDay.values());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("currency", country.currency());
        out.put("today", total(all.subList(29, 30)));
        out.put("week", total(all.subList(23, 30)));
        out.put("month", total(all));
        List<Map<String, Object>> days = all.subList(30 - span, 30);
        out.put("days", days);
        out.put("cashTotal", days.stream().map(d -> (BigDecimal) d.get("cash")).reduce(BigDecimal.ZERO, BigDecimal::add));
        out.put("onlineTotal", days.stream().map(d -> (BigDecimal) d.get("online")).reduce(BigDecimal.ZERO, BigDecimal::add));
        out.put("commissionOwed", ledger.balance(driverId, country.currency()).negate().max(BigDecimal.ZERO));
        return out;
    }

    private static Map<String, Object> total(List<Map<String, Object>> days) {
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("trips", days.stream().mapToInt(d -> (Integer) d.get("trips")).sum());
        t.put("earnings", days.stream().map(d -> (BigDecimal) d.get("earnings")).reduce(BigDecimal.ZERO, BigDecimal::add));
        return t;
    }
}
