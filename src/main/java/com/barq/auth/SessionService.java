package com.barq.auth;

import com.barq.common.ApiException;
import com.barq.config.SettingsRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.HexFormat;

// Opaque bearer tokens that stay valid until logout or revocation. Only their hash is stored.
@Service
public class SessionService {

    public record Session(long userId, Role role, String tokenHash) {}

    private final JdbcTemplate jdbc;
    private final SettingsRepository settings;
    private final SecureRandom random = new SecureRandom();

    public SessionService(JdbcTemplate jdbc, SettingsRepository settings) {
        this.jdbc = jdbc;
        this.settings = settings;
    }

    public String create(long userId, Role role, String appVersion) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = HexFormat.of().formatHex(bytes);
        String hash = hash(token);
        jdbc.update("INSERT INTO sessions (token_hash, user_id, role, app_version) VALUES (?,?,?,?)",
            hash, userId, role.name(), cut(appVersion));
        int cap = settings.intValue("session_cap", 5);
        if (cap > 0) {
            // Keeps the new session and the cap-1 most recently used others.
            jdbc.update("DELETE FROM sessions WHERE token_hash IN (SELECT token_hash FROM (" +
                    "SELECT token_hash FROM sessions WHERE user_id = ? AND role = ? AND token_hash <> ? " +
                    "ORDER BY last_seen_at DESC, created_at DESC LIMIT 1000 OFFSET ?) old)",
                userId, role.name(), hash, cap - 1);
        }
        return token;
    }

    // Checked on every call, so a suspended user or a removed role stops working at once.
    public Session require(String authorization, Role... allowed) {
        if (authorization == null || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)) throw signedOut();
        String hash = hash(authorization.substring(7).trim());
        Session session = jdbc.query(
                "SELECT s.user_id, s.role FROM sessions s " +
                "JOIN users u ON u.id = s.user_id AND u.status = 'ACTIVE' " +
                "JOIN user_roles r ON r.user_id = s.user_id AND r.role = s.role WHERE s.token_hash = ?",
                (rs, i) -> new Session(rs.getLong(1), Role.valueOf(rs.getString(2)), hash), hash)
            .stream().findFirst().orElseThrow(SessionService::signedOut);
        if (allowed.length > 0 && !Arrays.asList(allowed).contains(session.role()))
            throw new ApiException(403, "FORBIDDEN", "Not allowed for this account");
        jdbc.update("UPDATE sessions SET last_seen_at = CURRENT_TIMESTAMP(3) " +
            "WHERE token_hash = ? AND last_seen_at < CURRENT_TIMESTAMP(3) - INTERVAL 1 MINUTE", hash);
        return session;
    }

    public void end(Session session) {
        jdbc.update("DELETE FROM sessions WHERE token_hash = ?", session.tokenHash());
    }

    private static ApiException signedOut() {
        return new ApiException(401, "UNAUTHORIZED", "Sign in again");
    }

    private static String cut(String s) {
        return s == null || s.length() <= 40 ? s : s.substring(0, 40);
    }

    private static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
