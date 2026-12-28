package com.barq.driver;

import com.barq.audit.AuditService;
import com.barq.common.ApiException;
import com.barq.config.SettingsRepository;
import com.barq.notify.NotificationService;
import com.barq.notify.NotificationType;
import com.barq.realtime.Events;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

// Verification documents. Private: only the driver who uploaded one and administrators can read it.
@Service
public class DocumentService {

    public static final int MAX_BYTES = 5 * 1024 * 1024;

    private final JdbcTemplate jdbc;
    private final DriverService drivers;
    private final AuditService audit;
    private final Events events;
    private final NotificationService notifications;
    private final SettingsRepository settings;

    public DocumentService(JdbcTemplate jdbc, DriverService drivers, AuditService audit, Events events, NotificationService notifications, SettingsRepository settings) {
        this.notifications = notifications;
        this.settings = settings;
        this.jdbc = jdbc;
        this.drivers = drivers;
        this.audit = audit;
        this.events = events;
    }

    public List<Map<String, Object>> list(long driverId) {
        return jdbc.queryForList("SELECT d.id, d.type_key AS type, d.mime_type AS mimeType, d.size_bytes AS size, d.status, d.note, " +
            "d.uploaded_at AS uploadedAt, CAST(d.expires_on AS CHAR) AS expiresOn, t.has_expiry AS hasExpiry FROM driver_documents d " +
            "JOIN document_types t ON t.`key` = d.type_key WHERE d.driver_id = ? ORDER BY d.type_key", driverId);
    }

    // Replaces the previous document of the type. Anything new has to be reviewed.
    @Transactional
    public void upload(long driverId, String type, byte[] content) {
        if (drivers.profile(driverId) == null) throw new ApiException(409, "NO_VEHICLE", "Save your vehicle first");
        if (jdbc.queryForList("SELECT 1 FROM document_types WHERE `key` = ? AND enabled", type).isEmpty())
            throw ApiException.invalid("Unknown document type");
        if (content.length == 0 || content.length > MAX_BYTES) throw new ApiException(413, "TOO_LARGE", "The file must be at most 5 MB");
        String mime = sniff(content);
        jdbc.update("INSERT INTO driver_documents (driver_id, type_key, mime_type, size_bytes, content) VALUES (?,?,?,?,?) " +
            "ON DUPLICATE KEY UPDATE mime_type = VALUES(mime_type), size_bytes = VALUES(size_bytes), content = VALUES(content), " +
            "status = 'PENDING', note = NULL, expires_on = NULL, expiry_warned = FALSE, uploaded_at = CURRENT_TIMESTAMP(3), reviewed_by = NULL, reviewed_at = NULL",
            driverId, type, mime, content.length, content);
        drivers.backToReview(driverId);
    }

    // The type is read from the file itself; what the client claims is not trusted.
    private static String sniff(byte[] b) {
        if (b.length > 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) return "image/jpeg";
        if (b.length > 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') return "image/png";
        if (b.length > 5 && b[0] == '%' && b[1] == 'P' && b[2] == 'D' && b[3] == 'F') return "application/pdf";
        throw new ApiException(415, "FILE_TYPE", "Send a JPEG, PNG or PDF file");
    }

    // ownerId null = an administrator, who may read any.
    public ResponseEntity<byte[]> content(long id, Long ownerId) {
        var rows = jdbc.queryForList("SELECT mime_type, content FROM driver_documents WHERE id = ? AND (? IS NULL OR driver_id = ?)",
            id, ownerId, ownerId);
        if (rows.isEmpty()) throw new ApiException(404, "NOT_FOUND", "No such document");
        return ResponseEntity.ok()
            .header("Content-Type", (String) rows.get(0).get("mime_type"))
            .header("X-Content-Type-Options", "nosniff")
            .cacheControl(CacheControl.noStore())
            .body((byte[]) rows.get(0).get("content"));
    }

    @Transactional
    public void review(long adminId, long documentId, String status, String note, String expiresOn) {
        if (!"APPROVED".equals(status) && !"REJECTED".equals(status)) throw ApiException.invalid("status must be APPROVED or REJECTED");
        String reason = note == null || note.isBlank() ? null : note.trim();
        if (reason != null && reason.length() > 500) throw ApiException.invalid("note is too long");
        java.time.LocalDate expires = null;
        if (expiresOn != null && !expiresOn.isBlank()) {
            try {
                expires = java.time.LocalDate.parse(expiresOn.trim());
            } catch (java.time.format.DateTimeParseException e) {
                throw ApiException.invalid("expiresOn must be a date like 2027-05-31");
            }
            if (!"APPROVED".equals(status)) throw ApiException.invalid("expiresOn only goes with an approval");
            if (!expires.isAfter(today()) || expires.isAfter(today().plusYears(30))) throw ApiException.invalid("expiresOn must be a future date");
        }
        var rows = jdbc.queryForList("SELECT d.driver_id, d.type_key, t.required, t.name_en FROM driver_documents d " +
            "JOIN document_types t ON t.`key` = d.type_key WHERE d.id = ?", documentId);
        if (rows.isEmpty()) throw new ApiException(404, "NOT_FOUND", "No such document");
        long driverId = ((Number) rows.get(0).get("driver_id")).longValue();
        jdbc.update("UPDATE driver_documents SET status = ?, note = ?, expires_on = ?, expiry_warned = FALSE, reviewed_by = ?, " +
            "reviewed_at = CURRENT_TIMESTAMP(3) WHERE id = ?", status, reason, expires, adminId, documentId);
        audit.record(adminId, "DOCUMENT_" + status, AuditService.Subject.DRIVER, driverId, null, null, (String) rows.get(0).get("type_key"));
        // An approved driver cannot keep working with a required document that was turned down.
        if (status.equals("REJECTED") && Boolean.TRUE.equals(rows.get(0).get("required"))
                && "APPROVED".equals(drivers.profile(driverId).get("status")))
            drivers.setStatus(adminId, driverId, "NEEDS_INFO", reason != null ? reason : "Upload again: " + rows.get(0).get("name_en"));
        notifications.driver(driverId, NotificationType.valueOf("DOCUMENT_" + status), "documentType", rows.get(0).get("type_key"),
            "documentName", rows.get(0).get("name_en"));
        events.driver(driverId, "profile.updated");
    }

    private java.time.LocalDate today() {
        return java.time.LocalDate.now(java.time.ZoneId.of(settings.activeCountry().timezone()));
    }

    // Every morning: tell drivers whose approved document runs out soon, and turn down those that have run out. A driver
    // whose required document ran out goes back to "needs information" and gets no requests until a new one is approved.
    @org.springframework.scheduling.annotation.Scheduled(cron = "${barq.documents.expiry-cron:0 15 3 * * *}")
    public int checkExpiry() {
        int changed = 0;
        java.time.LocalDate today = today();
        int warnDays = settings.intValue("document_expiry_warn_days", 14);
        for (var d : jdbc.queryForList("SELECT d.id, d.driver_id, d.type_key, d.expires_on, t.required, t.name_en FROM driver_documents d " +
                "JOIN document_types t ON t.`key` = d.type_key WHERE d.status = 'APPROVED' AND d.expires_on IS NOT NULL AND d.expires_on <= ?",
                today.plusDays(warnDays))) {
            long id = ((Number) d.get("id")).longValue(), driverId = ((Number) d.get("driver_id")).longValue();
            java.time.LocalDate on = ((java.sql.Date) d.get("expires_on")).toLocalDate();
            if (!on.isAfter(today)) {
                jdbc.update("UPDATE driver_documents SET status = 'REJECTED', note = 'Expired', reviewed_at = CURRENT_TIMESTAMP(3) " +
                    "WHERE id = ? AND status = 'APPROVED'", id);
                audit.record(null, "DOCUMENT_EXPIRED", AuditService.Subject.DRIVER, driverId, null, null, (String) d.get("type_key"));
                if (Boolean.TRUE.equals(d.get("required")) && "APPROVED".equals(drivers.profile(driverId).get("status")))
                    drivers.setStatus(null, driverId, "NEEDS_INFO", "Upload again: " + d.get("name_en"));
                notifications.driver(driverId, NotificationType.DOCUMENT_EXPIRED, "documentType", d.get("type_key"), "documentName", d.get("name_en"));
                events.driver(driverId, "profile.updated");
                changed++;
            } else if (!Boolean.TRUE.equals(d.get("expiry_warned")) && jdbc.update(
                    "UPDATE driver_documents SET expiry_warned = TRUE WHERE id = ? AND expiry_warned = FALSE", id) > 0) {
                notifications.driver(driverId, NotificationType.DOCUMENT_EXPIRING, "documentType", d.get("type_key"),
                    "documentName", d.get("name_en"), "date", on.toString());
                changed++;
            }
        }
        return changed;
    }
}
