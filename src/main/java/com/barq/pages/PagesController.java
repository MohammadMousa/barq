package com.barq.pages;

import com.barq.audit.AuditService;
import com.barq.auth.Role;
import com.barq.auth.SessionService;
import com.barq.common.ApiException;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class PagesController {

    // A page is whatever HTML an administrator wrote or uploaded, so it is shown with nothing running: no scripts, forms
    // or plugins, whatever the file contains. Links may open, in a new window.
    private static final String POLICY = "sandbox allow-popups allow-popups-to-escape-sandbox; default-src 'none'; "
        + "style-src 'unsafe-inline'; img-src https: data:; font-src data:; base-uri 'none'; form-action 'none'";

    private final Pages pages;
    private final SessionService sessions;
    private final AuditService audit;

    public PagesController(Pages pages, SessionService sessions, AuditService audit) {
        this.pages = pages;
        this.sessions = sessions;
        this.audit = audit;
    }

    private long admin(String auth) {
        return sessions.require(auth, Role.ADMIN).userId();
    }

    // ── for the apps ─────────────────────────────────────────────────────────

    // Which pages exist, with the address of each, for a menu.
    @GetMapping("/public/pages")
    public Map<String, Object> list() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (var p : pages.publishedList()) {
            Map<String, Object> m = new LinkedHashMap<>(p);
            m.put("url", "/api/public/pages/" + p.get("page") + "?lang=" + p.get("lang"));
            out.add(m);
        }
        return Map.of("pages", out);
    }

    // The language asked for, else the other one.
    @GetMapping(value = "/public/pages/{page}", produces = "text/html;charset=UTF-8")
    public ResponseEntity<String> page(@PathVariable String page, @RequestParam(defaultValue = "en") String lang) {
        String first = "ar".equals(lang) ? "ar" : "en";
        Pages.check(page, first);
        var p = pages.published(page, first);
        if (p == null) p = pages.published(page, first.equals("ar") ? "en" : "ar");
        if (p == null) throw new ApiException(404, "NOT_FOUND", "Not found");
        return ResponseEntity.ok().cacheControl(CacheControl.noCache()).header("Content-Security-Policy", POLICY)
            .header("X-Content-Type-Options", "nosniff").header("Referrer-Policy", "no-referrer").body((String) p.get("html"));
    }

    // ── for the dashboard ────────────────────────────────────────────────────

    @GetMapping("/admin/pages")
    public List<Map<String, Object>> all(@RequestHeader(value = "Authorization", required = false) String auth) {
        admin(auth);
        List<Map<String, Object>> out = new ArrayList<>();
        for (String page : Pages.KEYS)
            for (String lang : Pages.LANGUAGES) {
                var p = pages.published(page, lang);
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("page", page);
                m.put("lang", lang);
                m.put("publishedVersion", p == null ? null : p.get("id"));
                m.put("publishedAt", p == null ? null : p.get("publishedAt"));
                m.put("hasDraft", pages.draft(page, lang) != null);
                out.add(m);
            }
        return out;
    }

    @GetMapping("/admin/pages/{page}/{lang}")
    public Map<String, Object> get(@RequestHeader(value = "Authorization", required = false) String auth,
                                   @PathVariable String page, @PathVariable String lang) {
        admin(auth);
        Pages.check(page, lang);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("page", page);
        m.put("lang", lang);
        m.put("draft", pages.draft(page, lang));
        m.put("published", pages.published(page, lang));
        m.put("versions", pages.versions(page, lang));
        return m;
    }

    @GetMapping("/admin/pages/{page}/{lang}/template")
    public Map<String, String> template(@RequestHeader(value = "Authorization", required = false) String auth,
                                        @PathVariable String page, @PathVariable String lang) {
        admin(auth);
        return Map.of("html", pages.template(page, lang));
    }

    @GetMapping("/admin/pages/{page}/{lang}/versions/{id}")
    public Map<String, Object> version(@RequestHeader(value = "Authorization", required = false) String auth,
                                       @PathVariable String page, @PathVariable String lang, @PathVariable long id) {
        admin(auth);
        Pages.check(page, lang);
        return pages.version(page, lang, id);
    }

    @PutMapping("/admin/pages/{page}/{lang}/draft")
    public Map<String, Object> save(@RequestHeader(value = "Authorization", required = false) String auth,
                                    @PathVariable String page, @PathVariable String lang, @RequestBody Map<String, String> body) {
        long adminId = admin(auth);
        pages.save(page, lang, body.get("html"), adminId);
        return get(auth, page, lang);
    }

    @DeleteMapping("/admin/pages/{page}/{lang}/draft")
    public Map<String, Object> discard(@RequestHeader(value = "Authorization", required = false) String auth,
                                       @PathVariable String page, @PathVariable String lang) {
        admin(auth);
        pages.discard(page, lang);
        return get(auth, page, lang);
    }

    @PostMapping("/admin/pages/{page}/{lang}/publish")
    public Map<String, Object> publish(@RequestHeader(value = "Authorization", required = false) String auth,
                                       @PathVariable String page, @PathVariable String lang) {
        long adminId = admin(auth);
        long id = pages.publish(page, lang, adminId);
        audit.record(adminId, "PAGE_PUBLISHED", AuditService.Subject.PAGE, id, null, null, page + " " + lang);
        return get(auth, page, lang);
    }

    // Puts an earlier version into the draft, to be looked at and published.
    @PostMapping("/admin/pages/{page}/{lang}/versions/{id}/restore")
    public Map<String, Object> restore(@RequestHeader(value = "Authorization", required = false) String auth,
                                       @PathVariable String page, @PathVariable String lang, @PathVariable long id) {
        long adminId = admin(auth);
        Pages.check(page, lang);
        pages.save(page, lang, (String) pages.version(page, lang, id).get("html"), adminId);
        audit.record(adminId, "PAGE_RESTORED", AuditService.Subject.PAGE, id, null, null, page + " " + lang);
        return get(auth, page, lang);
    }
}
