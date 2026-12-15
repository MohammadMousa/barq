package com.barq.ride;

import com.barq.common.Geo;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

// The one place that knows the routing provider (OSRM). Falls back to a straight-line estimate when it cannot answer.
@Service
public class RouteService {

    // path: [lat, lng] pairs to draw on a map.
    public record Route(int distanceMetres, int durationSeconds, List<double[]> path, boolean estimated) {}

    private static final Logger log = LoggerFactory.getLogger(RouteService.class);

    private final String osrmUrl;
    private final RestTemplate http;

    public RouteService(@Value("${barq.routing.osrm-url:}") String osrmUrl) {
        this.osrmUrl = osrmUrl.trim().replaceAll("/+$", "");
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(3));
        factory.setReadTimeout(Duration.ofSeconds(4));
        this.http = new RestTemplate(factory);
    }

    public Route route(Geo.Point from, Geo.Point to) {
        if (!osrmUrl.isEmpty()) {
            try {
                String url = String.format(Locale.ROOT, "%s/route/v1/driving/%.6f,%.6f;%.6f,%.6f?overview=full&geometries=geojson",
                    osrmUrl, from.lng(), from.lat(), to.lng(), to.lat());
                JsonNode route = http.getForObject(url, JsonNode.class).path("routes").path(0);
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
        double metres = Geo.distanceMetres(from, to) * 1.3;
        return new Route((int) Math.round(metres), (int) Math.round(metres / (30_000.0 / 3600)),
            List.of(new double[]{from.lat(), from.lng()}, new double[]{to.lat(), to.lng()}), true);
    }
}
