package com.barq.common;

public final class Geo {

    private Geo() {}

    public record Point(Double lat, Double lng) {
        public Point checked(String name) {
            if (lat == null || lng == null || !(Math.abs(lat) <= 90) || !(Math.abs(lng) <= 180))
                throw ApiException.invalid(name + " needs lat and lng");
            return this;
        }
    }

    // Degrees of latitude and longitude that cover `metres` around a latitude, for an indexed bounding box.
    public static double latDegrees(double metres) {
        return metres / 111_320.0;
    }

    public static double lngDegrees(double metres, double atLat) {
        return metres / (111_320.0 * Math.max(0.1, Math.cos(Math.toRadians(atLat))));
    }

    public static double distanceMetres(Point a, Point b) {
        double dLat = Math.toRadians(b.lat() - a.lat());
        double dLng = Math.toRadians(b.lng() - a.lng());
        double h = Math.pow(Math.sin(dLat / 2), 2)
            + Math.cos(Math.toRadians(a.lat())) * Math.cos(Math.toRadians(b.lat())) * Math.pow(Math.sin(dLng / 2), 2);
        return 2 * 6_371_000 * Math.asin(Math.sqrt(h));
    }
}
