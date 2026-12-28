package com.barq.geo;

import com.barq.common.ApiException;
import com.barq.common.Geo;
import com.barq.config.SettingsRepository;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MapsTest {

    static class Fixed implements MapsProvider {
        int searches;

        public String key() { return "fixed"; }
        public boolean searchAvailable() { return true; }
        public boolean exactRouting() { return true; }
        public Route route(List<Geo.Point> points) { return new Route(1234, 99, List.of(), false); }
        public List<Place> search(String q, String country, String language) {
            searches++;
            if (q.equals("down")) throw new Unavailable("no");
            return List.of(new Place(q + "|" + country + "|" + language, 1, 2));
        }
    }

    SettingsRepository settings(String searchOn) {
        var s = mock(SettingsRepository.class);
        when(s.value("address_search_enabled")).thenReturn(searchOn);
        when(s.activeCountry()).thenReturn(new SettingsRepository.Country("SA", java.util.Map.of(), "SAR", 2, "966", "Asia/Riyadh"));
        return s;
    }

    @Test
    void anotherProviderIsChosenByConfigurationAlone() {
        var other = new Fixed();
        var maps = new Maps(List.of(other), "fixed", settings("true"));
        assertEquals(1234, maps.route(List.of(new Geo.Point(1.0, 2.0), new Geo.Point(1.1, 2.1))).distanceMetres());
        assertEquals("fixed", maps.providerKey());
        assertThrows(IllegalStateException.class, () -> new Maps(List.of(other), "osm", settings("true")).route(List.of()));
    }

    @Test
    void searchChecksTheTextTheSwitchAndHandsTheCountryAndLanguageToTheProvider() {
        var provider = new Fixed();
        var maps = new Maps(List.of(provider), "fixed", settings("true"));
        assertEquals("olaya|sa|ar", maps.search(" olaya ", "ar").get(0).label());
        assertEquals("olaya|sa|en", maps.search("olaya", "fr").get(0).label(), "any other language is English");
        assertEquals(400, assertThrows(ApiException.class, () -> maps.search("ab", "en")).status());
        assertEquals(502, assertThrows(ApiException.class, () -> maps.search("down", "en")).status());
        var off = new Maps(List.of(provider), "fixed", settings("false"));
        assertEquals(409, assertThrows(ApiException.class, () -> off.search("olaya", "en")).status());
        assertFalse(off.searchEnabled());
    }

    @Test
    void coordinatesAreValidatedAndDistanceIsStraightLine() {
        var maps = new Maps(List.of(new Fixed()), "fixed", settings("true"));
        assertEquals(400, assertThrows(ApiException.class, () -> maps.validate(null, "pickup")).status());
        assertEquals(400, assertThrows(ApiException.class, () -> maps.validate(new Geo.Point(91.0, 0.0), "pickup")).status());
        double d = maps.distanceMetres(new Geo.Point(0.0, 0.0), new Geo.Point(0.0, 1.0));
        assertEquals(111_195, d, 300);
    }

    @Test
    void withoutAnOsrmServerRoutesAreEstimatedThroughEveryPoint() {
        var osm = new OsmMapsProvider("", "", 0, 1000, 1000, 1000, 1000);
        assertFalse(osm.exactRouting());
        assertFalse(osm.searchAvailable());
        var a = new Geo.Point(24.0, 46.0);
        var b = new Geo.Point(24.0, 46.1);
        var c = new Geo.Point(24.0, 46.2);
        var direct = osm.route(List.of(a, c));
        var viaB = osm.route(List.of(a, b, c));
        assertTrue(direct.estimated());
        assertEquals(3, viaB.path().size());
        assertEquals(direct.distanceMetres(), viaB.distanceMetres(), 5);
        assertThrows(MapsProvider.Unavailable.class, () -> osm.search("anything", "sa", "en"));
    }
}
