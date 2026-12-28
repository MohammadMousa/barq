package com.barq.ride;

import com.barq.auth.Role;
import com.barq.pages.Pages;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PagesTest extends RideFlowTestSupport {

    @Autowired Pages pages;

    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM page_versions");
    }

    HttpResponse<String> publicPage(String page, String lang) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/public/pages/" + page + "?lang=" + lang)).build(),
            HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void everyTemplateExistsInBothLanguagesWithTheNameFilledIn() {
        for (String page : Pages.KEYS)
            for (String lang : Pages.LANGUAGES) {
                String html = pages.template(page, lang);
                assertTrue(html.contains("<h1>"), page + lang);
                assertFalse(html.contains("{{"), page + lang + " has an unfilled placeholder");
                if (page.equals("terms")) assertTrue(html.contains(lang.equals("ar") ? "برق" : "Barq"), page + lang);
                assertTrue(html.contains("dir=\"" + (lang.equals("ar") ? "rtl" : "ltr") + "\""));
            }
    }

    @Test
    void aDraftIsPublishedAsANewVersionAndShownToEveryoneWithNothingRunning() throws Exception {
        var admin = admin();
        assertEquals(404, publicPage("terms", "en").statusCode(), "nothing published yet");
        assertEquals(409, call("POST", "/api/admin/pages/terms/en/publish", admin, null).status());

        String html = "<html><body><h1>Terms</h1><script>alert(1)</script></body></html>";
        var saved = ok("PUT", "/api/admin/pages/terms/en/draft", admin, Map.of("html", html));
        assertEquals(html, saved.path("draft").path("html").asText());
        assertEquals(404, publicPage("terms", "en").statusCode(), "a draft is not public");
        ok("PUT", "/api/admin/pages/terms/en/draft", admin, Map.of("html", html));   // replaces the draft, no second one

        var published = ok("POST", "/api/admin/pages/terms/en/publish", admin, null);
        assertTrue(published.path("draft").isNull());
        assertEquals(1, published.path("versions").size());
        var shown = publicPage("terms", "en");
        assertEquals(200, shown.statusCode());
        assertEquals(html, shown.body());
        assertTrue(shown.headers().firstValue("Content-Security-Policy").orElse("").startsWith("sandbox"), "scripts cannot run");
        assertEquals("nosniff", shown.headers().firstValue("X-Content-Type-Options").orElse(""));

        // Arabic falls back to the English page; a second version is numbered after the first.
        assertEquals(200, publicPage("terms", "ar").statusCode());
        ok("PUT", "/api/admin/pages/terms/en/draft", admin, Map.of("html", "<h1>v2</h1>"));
        ok("POST", "/api/admin/pages/terms/en/publish", admin, null);
        assertEquals("<h1>v2</h1>", publicPage("terms", "en").body());
        var versions = ok("GET", "/api/admin/pages/terms/en", admin, null).path("versions");
        assertEquals(2, versions.size());

        // Restoring puts the old version into the draft only.
        long first = versions.get(1).path("id").asLong();
        var restored = ok("POST", "/api/admin/pages/terms/en/versions/" + first + "/restore", admin, null);
        assertEquals(html, restored.path("draft").path("html").asText());
        assertEquals("<h1>v2</h1>", publicPage("terms", "en").body());
        ok("DELETE", "/api/admin/pages/terms/en/draft", admin, null);

        var list = ok("GET", "/api/public/pages", null, null).path("pages");
        assertEquals(1, list.size());
        assertEquals("/api/public/pages/terms?lang=en", list.get(0).path("url").asText());
    }

    @Test
    void onlyAdministratorsEditAndPagesAreChecked() {
        assertEquals(401, call("GET", "/api/admin/pages", null, null).status());
        assertEquals(403, call("GET", "/api/admin/pages", person(Role.CUSTOMER), null).status());
        var admin = admin();
        assertEquals(10, ok("GET", "/api/admin/pages", admin, null).size());
        assertEquals(404, call("GET", "/api/admin/pages/unknown/en", admin, null).status());
        assertEquals(400, call("PUT", "/api/admin/pages/terms/en/draft", admin, Map.of("html", "  ")).status());
        assertEquals(413, call("PUT", "/api/admin/pages/terms/en/draft", admin, Map.of("html", "x".repeat(200_001))).status());
        assertTrue(ok("GET", "/api/admin/pages/terms/ar/template", admin, null).path("html").asText().contains("<h1>"));
    }
}
