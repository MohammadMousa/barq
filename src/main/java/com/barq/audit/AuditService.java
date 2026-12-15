package com.barq.audit;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

// Append-only record of administrative and sensitive operations. Never put secrets in details.
@Service
public class AuditService {

    private final JdbcTemplate jdbc;

    public AuditService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void record(Long actorUserId, String action, String details) {
        jdbc.update("INSERT INTO audit_log (actor_user_id, action, details) VALUES (?,?,?)", actorUserId, action, details);
    }
}
