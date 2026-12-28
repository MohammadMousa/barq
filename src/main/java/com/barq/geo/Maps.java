package com.barq.geo;

import com.barq.common.ApiException;
import com.barq.common.Geo;
import com.barq.config.SettingsRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Locale;

// What the rest of Barq uses for anything on a map. It owns the rules that do not depend on a provider (checking
// coordinates, the straight-line distance, the settings that switch address search on) and asks the configured
// MapsProvider for routes and places.
@Service
public class Maps {

    private final List<MapsProvider> providers;
    private final String providerKey;
    private final SettingsRepository settings;

    public Maps(List<MapsProvider> providers, @Value("${barq.maps.provider:osm}") String providerKey, SettingsRepository settings) {
        this.providers = providers;
        this.providerKey = providerKey.trim();
        this.settings = settings;
    }

    private MapsProvider provider() {
        return providers.stream().filter(p -> p.key().equals(providerKey)).findFirst()
            .orElseThrow(() -> new IllegalStateException("No maps provider '" + providerKey + "' (barq.maps.provider)"));
    }

    public String providerKey() {
        return providerKey;
    }

    // ── coordinates ──────────────────────────────────────────────────────────

    // The point itself, or a 400 naming `what`.
    public Geo.Point validate(Geo.Point point, String what) {
        if (point == null) throw ApiException.invalid(what + " is required");
        return point.checked(what);
    }

    // As the crow flies, in metres.
    public double distanceMetres(Geo.Point a, Geo.Point b) {
        return Geo.distanceMetres(a, b);
    }

    // ── routes ───────────────────────────────────────────────────────────────

    public MapsProvider.Route route(List<Geo.Point> points) {
        return provider().route(points);
    }

    public boolean exactRouting() {
        return provider().exactRouting();
    }

    // ── addresses ────────────────────────────────────────────────────────────

    // On when the provider has address lookup and an administrator has not switched it off.
    public boolean searchEnabled() {
        return provider().searchAvailable() && "true".equals(settings.value("address_search_enabled"));
    }

    public List<MapsProvider.Place> search(String query, String language) {
        if (!searchEnabled()) throw new ApiException(409, "SERVICE_UNAVAILABLE", "Address search is not available");
        String q = query == null ? "" : query.trim();
        if (q.length() < 3 || q.length() > 100) throw ApiException.invalid("Search for 3-100 characters");
        String country = settings.activeCountry().code().toLowerCase(Locale.ROOT);
        try {
            return provider().search(q, country, "ar".equals(language) ? "ar" : "en");
        } catch (MapsProvider.Unavailable e) {
            throw new ApiException(502, "SERVICE_UNAVAILABLE", "Address search is not answering; tap the map instead");
        }
    }
}
