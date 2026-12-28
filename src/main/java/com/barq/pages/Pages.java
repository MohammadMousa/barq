package com.barq.pages;

import com.barq.common.ApiException;
import com.barq.config.SettingsRepository;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

// Policy pages: a draft and published versions per page and language. A page is a whole HTML document, written in the
// dashboard or uploaded as a file, and shown to people in the browser (see PagesController for how it is isolated).
@Service
public class Pages {

    public static final List<String> KEYS = List.of("terms", "privacy", "faq", "safety-tips", "driver-rules");
    public static final List<String> LANGUAGES = List.of("ar", "en");
    static final int MAX_BYTES = 200_000;

    private final JdbcTemplate jdbc;
    private final SettingsRepository settings;

    public Pages(JdbcTemplate jdbc, SettingsRepository settings) {
        this.jdbc = jdbc;
        this.settings = settings;
    }

    public static void check(String page, String lang) {
        if (!KEYS.contains(page) || !LANGUAGES.contains(lang)) throw new ApiException(404, "NOT_FOUND", "Not found");
    }

    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private static String resource(String name) {
        try (var in = new ClassPathResource("pages/" + name).getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // Starting text for a page, with the platform's name and support contact filled in. It is generic wording, not legal
    // advice: the operator must have it checked for their country before publishing.
    public String template(String page, String lang) {
        check(page, lang);
        String body = resource(page + "_" + lang + ".html");
        String title = body.substring(body.indexOf("<h1>") + 4, body.indexOf("</h1>"));
        String contact = settings.value("support_contact");
        if (contact == null || contact.isBlank()) contact = lang.equals("ar") ? "[أضف وسيلة التواصل]" : "[add a contact]";
        String name = settings.value(lang.equals("ar") ? "platform_name_ar" : "platform_name_en");
        return resource("_frame.html").replace("{{lang}}", lang).replace("{{dir}}", lang.equals("ar") ? "rtl" : "ltr")
            .replace("{{title}}", title).replace("{{body}}", body)
            .replace("{{platform}}", escape(name == null ? "" : name)).replace("{{contact}}", escape(contact));
    }

    public Map<String, Object> published(String page, String lang) {
        return one("SELECT id, html, saved_at AS publishedAt FROM page_versions WHERE page = ? AND lang = ? AND NOT draft ORDER BY id DESC LIMIT 1", page, lang);
    }

    public Map<String, Object> draft(String page, String lang) {
        return one("SELECT html, saved_at AS savedAt FROM page_versions WHERE page = ? AND lang = ? AND draft", page, lang);
    }

    public Map<String, Object> version(String page, String lang, long id) {
        var found = one("SELECT id, html, saved_at AS publishedAt FROM page_versions WHERE id = ? AND page = ? AND lang = ? AND NOT draft", id, page, lang);
        if (found == null) throw new ApiException(404, "NOT_FOUND", "Not found");
        return found;
    }

    public List<Map<String, Object>> versions(String page, String lang) {
        return jdbc.queryForList("SELECT v.id, v.saved_at AS publishedAt, u.full_name AS publishedBy FROM page_versions v " +
            "LEFT JOIN users u ON u.id = v.saved_by WHERE v.page = ? AND v.lang = ? AND NOT v.draft ORDER BY v.id DESC LIMIT 100", page, lang);
    }

    // Which pages are published, for the apps' menus.
    public List<Map<String, Object>> publishedList() {
        return jdbc.queryForList("SELECT page, lang, MAX(saved_at) AS updatedAt FROM page_versions WHERE NOT draft " +
            "GROUP BY page, lang ORDER BY page, lang");
    }

    @Transactional
    public void save(String page, String lang, String html, long user) {
        check(page, lang);
        if (html == null || html.isBlank()) throw ApiException.invalid("html is required");
        if (html.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES)
            throw new ApiException(413, "PAGE_TOO_LARGE", "A page may be 200 KB at most");
        jdbc.update("DELETE FROM page_versions WHERE page = ? AND lang = ? AND draft", page, lang);
        jdbc.update("INSERT INTO page_versions (page, lang, html, draft, saved_by) VALUES (?,?,?,TRUE,?)", page, lang, html, user);
    }

    public void discard(String page, String lang) {
        check(page, lang);
        jdbc.update("DELETE FROM page_versions WHERE page = ? AND lang = ? AND draft", page, lang);
    }

    // Publishing makes a new row, so versions are numbered in the order they were published.
    @Transactional
    public long publish(String page, String lang, long user) {
        check(page, lang);
        var draft = jdbc.queryForList("SELECT id, html FROM page_versions WHERE page = ? AND lang = ? AND draft FOR UPDATE", page, lang);
        if (draft.isEmpty()) throw new ApiException(409, "NO_DRAFT", "Save a draft first");
        jdbc.update("INSERT INTO page_versions (page, lang, html, draft, saved_by) VALUES (?,?,?,FALSE,?)", page, lang, draft.get(0).get("html"), user);
        long id = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        jdbc.update("DELETE FROM page_versions WHERE id = ?", draft.get(0).get("id"));
        return id;
    }

    private Map<String, Object> one(String sql, Object... args) {
        return jdbc.queryForList(sql, args).stream().findFirst().orElse(null);
    }
}
