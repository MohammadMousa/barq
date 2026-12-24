package com.barq.ledger;

import com.barq.realtime.Events;
import com.barq.notify.NotificationService;
import com.barq.notify.NotificationType;
import com.barq.audit.AuditService;
import com.barq.common.ApiException;
import com.barq.config.SettingsRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// The driver's money, as an append-only ledger. Negative balance = commission the driver owes.
@Service
public class LedgerService {

    private final JdbcTemplate jdbc;
    private final SettingsRepository settings;
    private final AuditService audit;

    private final NotificationService notifications;
    private final Events events;

    public LedgerService(JdbcTemplate jdbc, SettingsRepository settings, AuditService audit, NotificationService notifications,
                         Events events) {
        this.notifications = notifications;
        this.events = events;
        this.jdbc = jdbc;
        this.settings = settings;
        this.audit = audit;
    }

    // Called inside the transaction that confirms the cash. The unique (trip, type) key refuses a second posting.
    public void recordCashTrip(long driverId, long tripId, BigDecimal fare, BigDecimal commission, String currency) {
        String sql = "INSERT INTO ledger_entries (driver_id, type, amount, currency, trip_id, created_by) VALUES (?,?,?,?,?,?)";
        jdbc.update(sql, driverId, "CASH_COLLECTED", fare, currency, tripId, driverId);
        jdbc.update(sql, driverId, "COMMISSION", commission.negate(), currency, tripId, driverId);
    }

    // The platform holds the money, so the fare is owed to the driver and the commission taken from it. Both land in
    // the one balance, which is how online earnings pay off commission owed from cash trips.
    public void recordOnlineTrip(long driverId, long tripId, long paymentId, BigDecimal fare, BigDecimal commission, String currency) {
        String sql = "INSERT INTO ledger_entries (driver_id, type, amount, currency, trip_id, payment_id, created_by) VALUES (?,?,?,?,?,?,?)";
        jdbc.update(sql, driverId, "ONLINE_PAYMENT", fare, currency, tripId, paymentId, driverId);
        jdbc.update(sql, driverId, "COMMISSION", commission.negate(), currency, tripId, paymentId, driverId);
    }

    // A refund taken back from the driver, with the matching share of the commission returned.
    public void recordRefund(long driverId, long paymentId, BigDecimal amount, BigDecimal paid, BigDecimal commission,
                             String currency, int decimals) {
        String sql = "INSERT INTO ledger_entries (driver_id, type, amount, currency, payment_id, created_by) VALUES (?,?,?,?,?,?)";
        jdbc.update(sql, driverId, "REFUND", amount.negate(), currency, paymentId, driverId);
        BigDecimal back = commission.multiply(amount).divide(paid, decimals, java.math.RoundingMode.HALF_UP);
        if (back.signum() > 0) jdbc.update(sql, driverId, "COMMISSION_REVERSAL", back, currency, paymentId, driverId);
        events.driver(driverId, "wallet.updated");
    }

    public BigDecimal balance(long driverId, String currency) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM ledger_entries " +
            "WHERE driver_id = ? AND currency = ? AND type <> 'CASH_COLLECTED'", BigDecimal.class, driverId, currency);
    }

    public BigDecimal debtLimit(String countryCode) {
        return jdbc.queryForObject("SELECT debt_limit FROM fare_rules WHERE country_code = ?", BigDecimal.class, countryCode);
    }

    public boolean overDebtLimit(long driverId) {
        var country = settings.activeCountry();
        return balance(driverId, country.currency()).negate().compareTo(debtLimit(country.code())) > 0;
    }

    public Map<String, Object> wallet(long driverId) {
        var country = settings.activeCountry();
        BigDecimal balance = balance(driverId, country.currency());
        Map<String, Object> totals = jdbc.queryForMap(
            "SELECT COALESCE(SUM(IF(type = 'CASH_COLLECTED', amount, 0)), 0) AS cashCollected, " +
            "COALESCE(-SUM(IF(type IN ('COMMISSION','COMMISSION_REVERSAL'), amount, 0)), 0) AS commission, " +
            "COALESCE(SUM(IF(type = 'ONLINE_PAYMENT', amount, 0)), 0) AS onlinePayments, " +
            "COALESCE(-SUM(IF(type = 'REFUND', amount, 0)), 0) AS refunded, " +
            "COALESCE(SUM(IF(type = 'SETTLEMENT', amount, 0)), 0) AS settled, " +
            "COALESCE(-SUM(IF(type = 'PAYOUT', amount, 0)), 0) AS paidOut, " +
            "COALESCE(SUM(IF(type IN ('CASH_COLLECTED','ONLINE_PAYMENT'), amount, 0)), 0) AS grossEarnings " +
            "FROM ledger_entries WHERE driver_id = ? AND currency = ?", driverId, country.currency());
        List<Map<String, Object>> entries = jdbc.queryForList(
            "SELECT id, type, amount, currency, COALESCE(trip_id, (SELECT p.trip_id FROM payments p WHERE p.id = payment_id)) AS tripId, " +
            "note, created_at AS createdAt " +
            "FROM ledger_entries WHERE driver_id = ? ORDER BY id DESC LIMIT 100", driverId);
        Map<String, Object> wallet = new LinkedHashMap<>(totals);
        wallet.put("currency", country.currency());
        wallet.put("balance", balance);
        wallet.put("debt", balance.negate().max(BigDecimal.ZERO));
        wallet.put("payable", balance.max(BigDecimal.ZERO));
        wallet.put("debtLimit", debtLimit(country.code()));
        wallet.put("blocked", overDebtLimit(driverId));
        wallet.put("entries", entries);
        return wallet;
    }

    // An administrator records money the platform has paid to a driver, never more than it owes them.
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String, Object> payout(long adminId, long driverId, BigDecimal amount, String note, String key) {
        if (key == null || key.isBlank() || key.length() > 64) throw ApiException.invalid("idempotencyKey is required");
        if (jdbc.queryForList("SELECT user_id FROM driver_profiles WHERE user_id = ? FOR UPDATE", driverId).isEmpty())
            throw new ApiException(404, "NOT_FOUND", "No such driver");
        var previous = jdbc.queryForList("SELECT driver_id, amount, type FROM ledger_entries WHERE idempotency_key = ?", key);
        if (!previous.isEmpty()) {
            var p = previous.get(0);
            if (((Number) p.get("driver_id")).longValue() != driverId || !"PAYOUT".equals(p.get("type")) || amount == null
                    || ((BigDecimal) p.get("amount")).negate().compareTo(amount) != 0)
                throw new ApiException(409, "KEY_REUSED", "This idempotencyKey was used for another entry");
            return wallet(driverId);
        }
        var country = settings.activeCountry();
        BigDecimal payable = balance(driverId, country.currency()).max(BigDecimal.ZERO);
        if (amount == null || amount.signum() <= 0 || amount.stripTrailingZeros().scale() > country.currencyDecimals()
            || amount.compareTo(payable) > 0)
            throw ApiException.invalid("amount must be positive and no more than what is owed to the driver (" + payable + ")");
        jdbc.update("INSERT INTO ledger_entries (driver_id, type, amount, currency, created_by, note, idempotency_key) " +
            "VALUES (?, 'PAYOUT', ?, ?, ?, ?, ?)", driverId, amount.negate(), country.currency(), adminId, note, key);
        audit.record(adminId, "PAYOUT_RECORDED", AuditService.Subject.DRIVER, driverId, amount, country.currency(), note);
        events.driver(driverId, "wallet.updated");
        notifications.driver(driverId, NotificationType.PAYOUT_RECORDED, "amount", amount, "currency", country.currency());
        return wallet(driverId);
    }

    // A correction is a new entry: positive in the driver's favour, negative against. Nothing is ever edited.
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String, Object> adjust(long adminId, long driverId, BigDecimal amount, String note, String key) {
        if (key == null || key.isBlank() || key.length() > 64) throw ApiException.invalid("idempotencyKey is required");
        String reason = note == null ? "" : note.trim();
        if (reason.isEmpty() || reason.length() > 255) throw ApiException.invalid("note must say why (1-255 characters)");
        var country = settings.activeCountry();
        if (amount == null || amount.signum() == 0 || amount.stripTrailingZeros().scale() > country.currencyDecimals()
            || amount.abs().compareTo(new BigDecimal("1000000")) > 0)
            throw ApiException.invalid("amount must not be zero, with at most " + country.currencyDecimals() + " decimals");
        if (jdbc.queryForList("SELECT user_id FROM driver_profiles WHERE user_id = ? FOR UPDATE", driverId).isEmpty())
            throw new ApiException(404, "NOT_FOUND", "No such driver");
        var previous = jdbc.queryForList("SELECT driver_id, amount FROM ledger_entries WHERE idempotency_key = ?", key);
        if (!previous.isEmpty()) {
            var p = previous.get(0);
            if (((Number) p.get("driver_id")).longValue() != driverId || ((BigDecimal) p.get("amount")).compareTo(amount) != 0)
                throw new ApiException(409, "KEY_REUSED", "This idempotencyKey was used for another entry");
            return wallet(driverId);
        }
        jdbc.update("INSERT INTO ledger_entries (driver_id, type, amount, currency, created_by, note, idempotency_key) " +
            "VALUES (?, 'ADJUSTMENT', ?, ?, ?, ?, ?)", driverId, amount, country.currency(), adminId, reason, key);
        audit.record(adminId, "BALANCE_ADJUSTED", AuditService.Subject.DRIVER, driverId, amount, country.currency(), reason);
        events.driver(driverId, "wallet.updated");
        notifications.driver(driverId, NotificationType.BALANCE_ADJUSTED, "amount", amount, "currency", country.currency());
        return wallet(driverId);
    }

    // An administrator records commission a driver has paid. The key makes a repeated submission harmless.
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String, Object> settle(long adminId, long driverId, BigDecimal amount, String note, String key) {
        if (key == null || key.isBlank() || key.length() > 64) throw ApiException.invalid("idempotencyKey is required");
        // Serializes settlements of one driver.
        if (jdbc.queryForList("SELECT user_id FROM driver_profiles WHERE user_id = ? FOR UPDATE", driverId).isEmpty())
            throw new ApiException(404, "NOT_FOUND", "No such driver");
        var previous = jdbc.queryForList("SELECT driver_id, amount FROM ledger_entries WHERE idempotency_key = ?", key);
        if (!previous.isEmpty()) {
            var p = previous.get(0);
            if (((Number) p.get("driver_id")).longValue() != driverId || amount == null || ((BigDecimal) p.get("amount")).compareTo(amount) != 0)
                throw new ApiException(409, "KEY_REUSED", "This idempotencyKey was used for another settlement");
            return wallet(driverId);
        }
        var country = settings.activeCountry();
        BigDecimal debt = balance(driverId, country.currency()).negate();
        if (amount == null || amount.signum() <= 0 || amount.stripTrailingZeros().scale() > country.currencyDecimals()
            || amount.compareTo(debt) > 0)
            throw ApiException.invalid("amount must be positive and no more than the debt (" + debt.max(BigDecimal.ZERO) + ")");
        jdbc.update("INSERT INTO ledger_entries (driver_id, type, amount, currency, created_by, note, idempotency_key) " +
            "VALUES (?, 'SETTLEMENT', ?, ?, ?, ?, ?)", driverId, amount, country.currency(), adminId, note, key);
        audit.record(adminId, "COMMISSION_SETTLED", AuditService.Subject.DRIVER, driverId, amount, country.currency(), note);
        events.driver(driverId, "wallet.updated");
        notifications.driver(driverId, NotificationType.SETTLEMENT_RECORDED, "amount", amount, "currency", country.currency());
        return wallet(driverId);
    }
}
