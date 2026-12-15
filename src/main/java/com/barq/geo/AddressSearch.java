package com.barq.geo;

import com.barq.common.ApiException;
import com.barq.config.SettingsRepository;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import java.time.Duration;
import java.util.*;

// Address search with an OpenStreetMap Nominatim server. The public one allows one request a second and no
// search-as-you-type, so: searches happen when asked, answers are remembered, and requests are spaced.
@Service
public class AddressSearch {

    public record Place(String label, double lat, double lng) {}

    private static final Logger log = LoggerFactory.getLogger(AddressSearch.class);

    private final SettingsRepository settings;
    private final String url;
    private final RestTemplate http;
    private final long spacing;
    private long last;
    private final Map<String, List<Place>> recent = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, List<Place>> eldest) {
            return size() > 500;
        }
    };

    public AddressSearch(SettingsRepository settings, @Value("${barq.geocoding.url:}") String url,
                         @Value("${barq.geocoding.spacing-ms:1100}") long spacing) {
        this.spacing = spacing;
        this.settings = settings;
        this.url = url.trim().replaceAll("/+$", "");
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(8));
        this.http = new RestTemplate(factory);
    }

    public boolean enabled() {
        return !url.isEmpty() && "true".equals(settings.value("address_search_enabled"));
    }

    public synchronized List<Place> search(String query, String language) {
        if (!enabled()) throw new ApiException(409, "SERVICE_UNAVAILABLE", "Address search is not available");
        String q = query == null ? "" : query.trim();
        if (q.length() < 3 || q.length() > 100) throw ApiException.invalid("Search for 3-100 characters");
        String country = settings.activeCountry().code().toLowerCase(Locale.ROOT);
        String lang = "ar".equals(language) ? "ar" : "en";
        String key = country + "|" + lang + "|" + q.toLowerCase(Locale.ROOT);
        var known = recent.get(key);
        if (known != null) return known;
        long wait = last + spacing - System.currentTimeMillis();
        try {
            if (wait > 0) Thread.sleep(wait);
            last = System.currentTimeMillis();
            var uri = UriComponentsBuilder.fromHttpUrl(url + "/search").queryParam("format", "jsonv2").queryParam("limit", 6)
                .queryParam("countrycodes", country).queryParam("accept-language", lang).queryParam("q", "{q}").build(q);
            var headers = new HttpHeaders();
            headers.set("User-Agent", "Barq/1.0");
            JsonNode found = http.exchange(uri, HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class).getBody();
            List<Place> places = new ArrayList<>();
            for (JsonNode p : found) places.add(new Place(p.path("display_name").asText(), p.path("lat").asDouble(), p.path("lon").asDouble()));
            recent.put(key, places);
            return places;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ApiException(503, "SERVICE_UNAVAILABLE", "Address search is busy");
        } catch (RuntimeException e) {
            log.warn("Address search failed: {}", e.getClass().getSimpleName());
            throw new ApiException(502, "SERVICE_UNAVAILABLE", "Address search is not answering; tap the map instead");
        }
    }
}
