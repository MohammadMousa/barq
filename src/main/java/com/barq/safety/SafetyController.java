package com.barq.safety;

import com.barq.auth.Role;
import com.barq.auth.SessionService;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class SafetyController {

    public record Position(BigDecimal lat, BigDecimal lng) {}

    public record NoteBody(String note) {}

    private final SafetyService safety;
    private final SessionService sessions;

    public SafetyController(SafetyService safety, SessionService sessions) {
        this.safety = safety;
        this.sessions = sessions;
    }

    @PostMapping("/customer/trips/{id}/share")
    public Map<String, Object> share(@RequestHeader(value = "Authorization", required = false) String auth, @PathVariable long id) {
        return safety.share(sessions.require(auth, Role.CUSTOMER).userId(), id);
    }

    @PostMapping("/customer/trips/{id}/sos")
    public Map<String, Object> customerSos(@RequestHeader(value = "Authorization", required = false) String auth, @PathVariable long id,
                                           @RequestBody(required = false) Position at) {
        return safety.sos(Role.CUSTOMER, sessions.require(auth, Role.CUSTOMER).userId(), id, at == null ? null : at.lat(), at == null ? null : at.lng());
    }

    @PostMapping("/driver/trips/{id}/sos")
    public Map<String, Object> driverSos(@RequestHeader(value = "Authorization", required = false) String auth, @PathVariable long id,
                                         @RequestBody(required = false) Position at) {
        return safety.sos(Role.DRIVER, sessions.require(auth, Role.DRIVER).userId(), id, at == null ? null : at.lat(), at == null ? null : at.lng());
    }

    // For the person who was given the link: no sign-in, so the link itself is the secret.
    @GetMapping("/public/trips/{token}")
    public ResponseEntity<Map<String, Object>> followed(@PathVariable String token) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("Referrer-Policy", "no-referrer").body(safety.followed(token));
    }

    @GetMapping(value = "/public/track/{token}", produces = MediaType.TEXT_HTML_VALUE + ";charset=UTF-8")
    public ResponseEntity<String> page(@PathVariable String token, @RequestHeader(value = "Accept-Language", required = false) String language) {
        if (token == null || !token.matches("[0-9a-f]{32}")) return ResponseEntity.status(404).build();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("Referrer-Policy", "no-referrer")
            .header("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; connect-src 'self'; "
                + "base-uri 'none'; form-action 'none'")
            .body(TrackingPage.html(token, language != null && language.toLowerCase().startsWith("ar")));
    }

    // ── administrators ───────────────────────────────────────────────────────

    @GetMapping("/admin/sos")
    public List<Map<String, Object>> alerts(@RequestHeader(value = "Authorization", required = false) String auth,
                                            @RequestParam(defaultValue = "false") boolean onlyOpen) {
        sessions.require(auth, Role.ADMIN);
        return safety.alerts(onlyOpen);
    }

    @PostMapping("/admin/sos/{id}/resolve")
    public void resolve(@RequestHeader(value = "Authorization", required = false) String auth, @PathVariable long id,
                        @RequestBody(required = false) NoteBody body) {
        safety.resolve(sessions.require(auth, Role.ADMIN).userId(), id, body == null ? null : body.note());
    }
}
