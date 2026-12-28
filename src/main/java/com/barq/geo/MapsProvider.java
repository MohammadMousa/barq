package com.barq.geo;

import com.barq.common.Geo;

import java.util.List;

// A source of map data: address lookup and routes. OpenStreetMap services are the first implementation; another provider
// (Google, Mapbox, a regional one) is one more class selected with `barq.maps.provider`. Trip and dispatch code never
// use a provider directly: they use Maps.
public interface MapsProvider {

    record Place(String label, double lat, double lng) {}

    // path: [lat, lng] pairs to draw on a map. estimated: a straight-line guess because the provider could not answer.
    record Route(int distanceMetres, int durationSeconds, List<double[]> path, boolean estimated) {}

    // A lookup could not be done (not set up, or the provider did not answer).
    class Unavailable extends RuntimeException {
        public Unavailable(String message) {
            super(message);
        }
    }

    // The key in configuration.
    String key();

    // Whether address lookup is set up.
    boolean searchAvailable();

    // Whether routes come from the provider (false: they are straight-line estimates).
    boolean exactRouting();

    // A route through the points in order. Falls back to an estimate when the provider cannot answer.
    Route route(List<Geo.Point> points);

    // Places matching text, within a country (ISO code, lower case), labelled in `language` (en or ar).
    List<Place> search(String query, String countryCode, String language);
}
