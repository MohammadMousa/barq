package com.barq.audit;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;

// Append-only record of administrative and sensitive operations. Never put secrets in it. An entry is an action code
// plus what it was about, in fields, so a screen can word it in any language.
@Service
public class AuditService {

    // What an entry is about.
    public enum Subject { DRIVER, CUSTOMER, USER, PAYMENT, REFUND, TRIP, RATING, SETTING, PAGE }

    private final JdbcTemplate jdbc;

    public AuditService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void record(Long actorUserId, String action, String details) {
        jdbc.update("INSERT INTO audit_log (actor_user_id, action, details) VALUES (?,?,?)", actorUserId, action, details);
    }

    // note: text a person typed, or the name of a setting; amount and currency: money the entry moved.
    public void record(Long actorUserId, String action, Subject type, Long subjectId, BigDecimal amount, String currency, String note) {
        jdbc.update("INSERT INTO audit_log (actor_user_id, action, subject_type, subject_id, amount, currency, note) VALUES (?,?,?,?,?,?,?)",
            actorUserId, action, type == null ? null : type.name(), subjectId, amount, currency,
            note == null ? null : note.length() > 500 ? note.substring(0, 500) : note);
    }

    public void record(Long actorUserId, String action, Subject type, Long subjectId) {
        record(actorUserId, action, type, subjectId, null, null, null);
    }
}
