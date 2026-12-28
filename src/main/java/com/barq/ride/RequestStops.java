package com.barq.ride;

import com.barq.common.ApiException;
import com.barq.common.Geo;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

// The stops of a ride, in the order the driver visits them.
@Component
public class RequestStops {

    public record Stop(Double lat, Double lng, String address) {}

    private final JdbcTemplate jdbc;

    public RequestStops(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // Checks the stops and returns them as points; the caller decides whether stops are allowed at all.
    public static List<Geo.Point> points(List<Stop> stops, int max) {
        if (stops == null || stops.isEmpty()) return List.of();
        if (stops.size() > max) throw new ApiException(400, "TOO_MANY_STOPS", "Too many stops", Map.of("maxStops", max));
        return stops.stream().map(s -> new Geo.Point(s == null ? null : s.lat(), s == null ? null : s.lng()).checked("stop")).toList();
    }

    public void save(long requestId, List<Stop> stops) {
        if (stops == null) return;
        int position = 1;
        for (Stop s : stops)
            jdbc.update("INSERT INTO request_stops (request_id, position, lat, lng, address) VALUES (?,?,?,?,?)",
                requestId, position++, s.lat(), s.lng(), s.address() == null || s.address().isBlank() ? null
                    : s.address().trim().substring(0, Math.min(255, s.address().trim().length())));
    }

    public List<Map<String, Object>> of(long requestId) {
        return jdbc.queryForList("SELECT position, lat, lng, address, reached_at AS reachedAt FROM request_stops " +
            "WHERE request_id = ? ORDER BY position", requestId);
    }

    // Adds `stops` to a request or trip row; `idKey` names the column holding the request id.
    public Map<String, Object> attach(Map<String, Object> row, String idKey) {
        if (row != null) row.put("stops", of(((Number) row.get(idKey)).longValue()));
        return row;
    }

    // One query for a whole list, for the dashboard's long lists.
    public List<Map<String, Object>> attachBatch(List<Map<String, Object>> rows, String idKey) {
        if (rows.isEmpty()) return rows;
        var ids = rows.stream().map(r -> ((Number) r.get(idKey)).longValue()).distinct().toList();
        var found = jdbc.queryForList("SELECT request_id AS requestId, position, lat, lng, address, reached_at AS reachedAt " +
            "FROM request_stops WHERE request_id IN (" + String.join(",", ids.stream().map(i -> "?").toList()) + ") ORDER BY request_id, position",
            ids.toArray());
        Map<Long, List<Map<String, Object>>> byRequest = new java.util.HashMap<>();
        for (var f : found) {
            long id = ((Number) f.remove("requestId")).longValue();
            byRequest.computeIfAbsent(id, k -> new java.util.ArrayList<>()).add(f);
        }
        for (var r : rows) r.put("stops", byRequest.getOrDefault(((Number) r.get(idKey)).longValue(), List.of()));
        return rows;
    }

    public List<Map<String, Object>> attachAll(List<Map<String, Object>> rows, String idKey) {
        rows.forEach(r -> attach(r, idKey));
        return rows;
    }
}
