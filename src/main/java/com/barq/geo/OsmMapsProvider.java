package com.barq.geo;

import com.barq.common.Geo;
import com.barq.integration.Integrations;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

// OpenStreetMap services: OSRM for routes and Nominatim for addresses. Each is optional; without an OSRM server routes
// are straight-line estimates. The public Nominatim server allows one request a second and no search-as-you-type, so
// searches happen when asked, answers are remembered and requests are spaced.
@Component
public class OsmMapsProvider implements MapsProvider {

    private static final Logger log = LoggerFactory.getLogger(OsmMapsProvider.class);

    private final String osrmUrl;
    private final String nominatimUrl;
    private final long spacing;
    private final RestTemplate osrm;
    private final RestTemplate nominatim;
    private long last;
    private final Map<String, List<Place>> recent = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, List<Place>> eldest) {
            return size() > 500;
        }
    };

    public OsmMapsProvider(@Value("${barq.routing.osrm-url:}") String osrmUrl,
                           @Value("${barq.geocoding.url:}") String nominatimUrl,
                           @Value("${barq.geocoding.spacing-ms:1100}") long spacing,
                           @Value("${barq.integration.osrm.connect-timeout-ms:3000}") int osrmConnect,
                           @Value("${barq.integration.osrm.read-timeout-ms:4000}") int osrmRead,
                           @Value("${barq.integration.nominatim.connect-timeout-ms:5000}") int nominatimConnect,
                           @Value("${barq.integration.nominatim.read-timeout-ms:8000}") int nominatimRead) {
        this.osrmUrl = osrmUrl.trim().replaceAll("/+$", "");
        this.nominatimUrl = nominatimUrl.trim().replaceAll("/+$", "");
        this.spacing = spacing;
        this.osrm = Integrations.template(osrmConnect, osrmRead);
        this.nominatim = Integrations.template(nominatimConnect, nominatimRead);
    }

    @Override
    public String key() {
        return "osm";
    }

    @Override
    public boolean searchAvailable() {
        return !nominatimUrl.isEmpty();
    }

    @Override
    public boolean exactRouting() {
        return !osrmUrl.isEmpty();
    }

    @Override
    public Route route(List<Geo.Point> points) {
        if (!osrmUrl.isEmpty()) {
            try {
                StringBuilder coords = new StringBuilder();
                for (Geo.Point p : points)
                    coords.append(coords.length() == 0 ? "" : ";").append(String.format(Locale.ROOT, "%.6f,%.6f", p.lng(), p.lat()));
                String url = osrmUrl + "/route/v1/driving/" + coords + "?overview=full&geometries=geojson";
                JsonNode route = Integrations.call("osrm", "route", 2, () -> osrm.getForObject(url, JsonNode.class)).path("routes").path(0);
                if (!route.isMissingNode()) {
                    List<double[]> path = new ArrayList<>();
                    for (JsonNode c : route.path("geometry").path("coordinates"))
                        path.add(new double[]{c.get(1).asDouble(), c.get(0).asDouble()});
                    return new Route((int) Math.round(route.path("distance").asDouble()),
                        (int) Math.round(route.path("duration").asDouble()), path, false);
                }
            } catch (RuntimeException e) {
                // The address holds the customer's coordinates, so only the kind of failure is logged.
                log.warn("Routing failed ({}); estimating", e.getClass().getSimpleName());
            }
        }
        // Roads are longer than the straight line, and city driving averages about 30 km/h.
        double metres = 0;
        List<double[]> path = new ArrayList<>();
        for (int i = 0; i < points.size(); i++) {
            path.add(new double[]{points.get(i).lat(), points.get(i).lng()});
            if (i > 0) metres += Geo.distanceMetres(points.get(i - 1), points.get(i)) * 1.3;
        }
        return new Route((int) Math.round(metres), (int) Math.round(metres / (30_000.0 / 3600)), path, true);
    }

    @Override
    public synchronized List<Place> search(String q, String country, String lang) {
        if (!searchAvailable()) throw new Unavailable("Address search is not set up");
        String key = country + "|" + lang + "|" + q.toLowerCase(Locale.ROOT);
        var known = recent.get(key);
        if (known != null) return known;
        long wait = last + spacing - System.currentTimeMillis();
        try {
            if (wait > 0) Thread.sleep(wait);
            last = System.currentTimeMillis();
            var uri = UriComponentsBuilder.fromHttpUrl(nominatimUrl + "/search").queryParam("format", "jsonv2").queryParam("limit", 6)
                .queryParam("countrycodes", country).queryParam("accept-language", lang).queryParam("q", "{q}").build(q);
            var headers = new HttpHeaders();
            headers.set("User-Agent", "Barq/1.0");
            JsonNode found = Integrations.call("nominatim", "search", 2,
                () -> nominatim.exchange(uri, HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class).getBody());
            List<Place> places = new ArrayList<>();
            for (JsonNode p : found) places.add(new Place(p.path("display_name").asText(), p.path("lat").asDouble(), p.path("lon").asDouble()));
            recent.put(key, places);
            return places;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Unavailable("Address search is busy");
        } catch (RuntimeException e) {
            log.warn("Address search failed: {}", e.getClass().getSimpleName());
            throw new Unavailable("Address search is not answering");
        }
    }
}
