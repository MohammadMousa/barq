package com.barq.ride;

import com.barq.payment.PaymentMethods;
import com.barq.notify.NotificationService;
import com.barq.notify.NotificationType;
import com.barq.common.ApiException;
import com.barq.common.Geo;
import com.barq.geo.Maps;
import com.barq.geo.MapsProvider;
import com.barq.common.PhoneNumbers;
import com.barq.config.SettingsRepository;
import com.barq.driver.DriverService;
import com.barq.ledger.LedgerService;
import com.barq.realtime.Events;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

// Requests and competing offers, up to the moment a trip exists.
//
// Everything that changes who gets a request locks in one order: the driver's profile row, then the request row.
// That serializes two accepts of one request, and two accepts of one driver. Driver first, because accepting also
// closes the driver's offers on other requests, which touches those requests. Callers retry the rare deadlock left.
@Service
public class MarketplaceService {

    public record Parcel(String category, String size, String description, String recipientName, String recipientPhone) {}

    public record NewRequest(String service, Geo.Point pickup, String pickupAddress, Geo.Point dropoff, String dropoffAddress,
                             Integer passengers, String notes, BigDecimal price, Parcel parcel, String paymentMethod,
                             java.time.Instant scheduledAt, List<RequestStops.Stop> stops) {}

    private static final String REQUEST_COLUMNS =
        "r.id, r.service, r.status, r.currency, r.pickup_lat AS pickupLat, r.pickup_lng AS pickupLng, " +
        "r.pickup_address AS pickupAddress, r.dropoff_lat AS dropoffLat, r.dropoff_lng AS dropoffLng, " +
        "r.dropoff_address AS dropoffAddress, r.passengers, r.notes, r.distance_m AS distanceMetres, " +
        "r.duration_s AS durationSeconds, r.suggested_fare AS suggestedFare, r.min_price AS minPrice, " +
        "r.max_price AS maxPrice, r.proposed_price AS proposedPrice, r.expires_at AS expiresAt, r.created_at AS createdAt, " +
        "r.parcel_category AS parcelCategory, r.parcel_size AS parcelSize, r.parcel_description AS parcelDescription, " +
        "r.payment_method AS paymentMethod, r.scheduled_at AS scheduledAt";

    private final JdbcTemplate jdbc;
    private final SettingsRepository settings;
    private final Maps maps;
    private final FareService fares;
    private final DriverService drivers;
    private final LedgerService ledger;
    private final Events events;
    private final NotificationService notifications;
    private final PaymentMethods payments;
    private final com.barq.config.FeatureFlags flags;
    private final RequestStops stops;
    private final SecureRandom random = new SecureRandom();

    public MarketplaceService(JdbcTemplate jdbc, SettingsRepository settings, Maps maps, FareService fares,
                              DriverService drivers, LedgerService ledger, Events events, NotificationService notifications,
                              PaymentMethods payments, com.barq.config.FeatureFlags flags, RequestStops stops) {
        this.stops = stops;
        this.flags = flags;
        this.payments = payments;
        this.notifications = notifications;
        this.jdbc = jdbc;
        this.settings = settings;
        this.maps = maps;
        this.fares = fares;
        this.drivers = drivers;
        this.ledger = ledger;
        this.events = events;
    }

    public Map<String, Object> estimate(Geo.Point pickup, Geo.Point dropoff, List<RequestStops.Stop> stopList) {
        var country = settings.activeCountry();
        var route = route(pickup, dropoff, stopPoints("RIDE", stopList));
        var price = fares.price(country, route.distanceMetres());
        return Map.of("currency", country.currency(), "distanceMetres", route.distanceMetres(),
            "durationSeconds", route.durationSeconds(), "path", route.path(),
            "suggestedFare", price.suggested(), "minPrice", price.min(), "maxPrice", price.max());
    }

    // Stops are for rides only and need the feature switched on.
    private List<Geo.Point> stopPoints(String service, List<RequestStops.Stop> list) {
        if (list == null || list.isEmpty()) return List.of();
        if (!flags.enabled(com.barq.config.FeatureFlags.MULTIPLE_STOPS))
            throw new ApiException(409, "FEATURE_OFF", "Stops are not available");
        if (!service.equals("RIDE")) throw ApiException.invalid("A parcel cannot have stops");
        return RequestStops.points(list, settings.intValue("max_stops", 3));
    }

    private MapsProvider.Route route(Geo.Point pickup, Geo.Point dropoff, List<Geo.Point> between) {
        maps.validate(pickup, "pickup");
        maps.validate(dropoff, "dropoff");
        List<Geo.Point> all = new java.util.ArrayList<>();
        all.add(pickup);
        all.addAll(between);
        all.add(dropoff);
        var route = maps.route(all);
        if (route.distanceMetres() < 100) throw new ApiException(400, "TOO_CLOSE", "Pickup and destination are too close");
        if (route.distanceMetres() > settings.intValue("max_trip_km", 150) * 1000)
            throw new ApiException(400, "TOO_FAR", "This route is too long");
        return route;
    }

    // Repeating a call with the same key answers with the request it made the first time.
    public long create(long customerId, NewRequest in, String key) {
        if (key != null && key.length() > 64) throw ApiException.invalid("Idempotency-Key is too long");
        var existing = byKey(customerId, key);
        if (existing != null) return existing;
        String service = in.service() == null ? "RIDE" : in.service();
        if (!service.equals("RIDE") && !service.equals("PARCEL")) throw ApiException.invalid("service must be RIDE or PARCEL");
        if (!"true".equals(settings.value("service_" + service.toLowerCase(Locale.ROOT) + "_enabled")))
            throw new ApiException(409, "SERVICE_UNAVAILABLE", "This service is not available");
        var country = settings.activeCountry();
        boolean ride = service.equals("RIDE");
        int passengers = !ride ? 0 : in.passengers() == null ? 1 : in.passengers();
        if (ride && (passengers < 1 || passengers > 8)) throw ApiException.invalid("passengers must be 1-8");
        Parcel parcel = ride ? new Parcel(null, null, null, null, null) : checkParcel(in.parcel(), country.callingCode());
        String payment = in.paymentMethod() == null ? "cash" : in.paymentMethod();
        if (!payments.available(country.code(), payment))
            throw new ApiException(409, "PAYMENT_UNAVAILABLE", "This payment method is not available");
        if (!jdbc.queryForList("SELECT 1 FROM trips WHERE customer_id = ? AND status = 'COMPLETED' AND payment_method <> 'cash' " +
                "AND paid_at IS NULL LIMIT 1", customerId).isEmpty())
            throw new ApiException(409, "UNPAID_TRIP", "Pay your last trip first");
        var route = route(in.pickup(), in.dropoff(), stopPoints(service, in.stops()));
        var price = fares.price(country, route.distanceMetres());
        BigDecimal proposed = checkPrice(in.price(), price.min(), price.max(), country.currencyDecimals());
        if (in.scheduledAt() != null) return schedule(customerId, in, key, service, passengers, parcel, payment, country, route, price, proposed);
        if (!jdbc.queryForList("SELECT 1 FROM trips WHERE active_customer = ?", customerId).isEmpty())
            throw new ApiException(409, "TRIP_RUNNING", "You already have a trip");
        expireDue();
        long id;
        try {
            jdbc.update("INSERT INTO ride_requests (customer_id, country_code, currency, pickup_lat, pickup_lng, pickup_address, " +
                    "dropoff_lat, dropoff_lng, dropoff_address, passengers, notes, distance_m, duration_s, suggested_fare, " +
                    "min_price, max_price, proposed_price, idempotency_key, service, parcel_category, parcel_size, parcel_description, " +
                    "recipient_name, recipient_phone, payment_method, expires_at) " +
                    "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?, CURRENT_TIMESTAMP(3) + INTERVAL ? SECOND)",
                customerId, country.code(), country.currency(), in.pickup().lat(), in.pickup().lng(), cut(in.pickupAddress(), 255),
                in.dropoff().lat(), in.dropoff().lng(), cut(in.dropoffAddress(), 255), passengers, cut(in.notes(), 500),
                route.distanceMetres(), route.durationSeconds(), price.suggested(), price.min(), price.max(), proposed, key,
                service, parcel.category(), parcel.size(), parcel.description(), parcel.recipientName(), parcel.recipientPhone(), payment,
                settings.intValue("request_ttl_seconds", 300));
            id = jdbc.queryForObject("SELECT id FROM ride_requests WHERE open_customer = ?", Long.class, customerId);
        } catch (DuplicateKeyException e) {
            var again = byKey(customerId, key);
            if (again != null) return again;
            throw new ApiException(409, "REQUEST_OPEN", "You already have an open request");
        }
        stops.save(id, in.stops());
        notifications.customer(customerId, NotificationType.REQUEST_CREATED, "requestId", id);
        var near = nearbyDrivers(id);
        for (long driverId : near) events.driver(driverId, "request.new", "requestId", id);
        notifications.drivers(near, NotificationType.NEW_REQUEST, "requestId", id, "price", proposed, "currency", country.currency());
        return id;
    }

    // A booking for later. It waits as SCHEDULED; activateDue() opens it before the pickup time.
    private long schedule(long customerId, NewRequest in, String key, String service, int passengers, Parcel parcel, String payment,
                          SettingsRepository.Country country, MapsProvider.Route route, FareService.Price price, BigDecimal proposed) {
        if (!flags.enabled(com.barq.config.FeatureFlags.SCHEDULED_RIDES))
            throw new ApiException(409, "FEATURE_OFF", "Booking for later is not available");
        var now = java.time.Instant.now();
        var earliest = now.plus(java.time.Duration.ofMinutes(settings.intValue("scheduled_min_lead_minutes", 30)));
        var latest = now.plus(java.time.Duration.ofDays(settings.intValue("scheduled_max_days", 7)));
        if (in.scheduledAt().isBefore(earliest) || in.scheduledAt().isAfter(latest))
            throw new ApiException(400, "SCHEDULE_OUT_OF_RANGE", "Choose a time later than the minimum notice and within the allowed days",
                Map.of("earliest", earliest.toString(), "latest", latest.toString()));
        if (jdbc.queryForObject("SELECT COUNT(*) FROM ride_requests WHERE customer_id = ? AND status = 'SCHEDULED'", Integer.class, customerId)
            >= settings.intValue("scheduled_max_pending", 3))
            throw new ApiException(409, "TOO_MANY_BOOKINGS", "You have too many bookings waiting");
        java.sql.Timestamp at = java.sql.Timestamp.from(in.scheduledAt());
        try {
            jdbc.update("INSERT INTO ride_requests (customer_id, status, country_code, currency, pickup_lat, pickup_lng, pickup_address, " +
                    "dropoff_lat, dropoff_lng, dropoff_address, passengers, notes, distance_m, duration_s, suggested_fare, " +
                    "min_price, max_price, proposed_price, idempotency_key, service, parcel_category, parcel_size, parcel_description, " +
                    "recipient_name, recipient_phone, payment_method, expires_at, scheduled_at) " +
                    "VALUES (?,'SCHEDULED',?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                customerId, country.code(), country.currency(), in.pickup().lat(), in.pickup().lng(), cut(in.pickupAddress(), 255),
                in.dropoff().lat(), in.dropoff().lng(), cut(in.dropoffAddress(), 255), passengers, cut(in.notes(), 500),
                route.distanceMetres(), route.durationSeconds(), price.suggested(), price.min(), price.max(), proposed, key,
                service, parcel.category(), parcel.size(), parcel.description(), parcel.recipientName(), parcel.recipientPhone(), payment,
                at, at);
        } catch (DuplicateKeyException e) {
            var again = byKey(customerId, key);
            if (again != null) return again;
            throw e;
        }
        long id = jdbc.queryForObject("SELECT MAX(id) FROM ride_requests WHERE customer_id = ? AND status = 'SCHEDULED'", Long.class, customerId);
        stops.save(id, in.stops());
        return id;
    }

    // Opens bookings whose time is near. A customer who is busy (an open request or a trip) is tried again at the next
    // tick; one still blocked after the booked time plus the request window loses the booking.
    @Scheduled(fixedDelay = 5000)
    public void activateDue() {
        int ttl = settings.intValue("request_ttl_seconds", 300);
        var due = jdbc.queryForList("SELECT id, customer_id, proposed_price, currency, " +
            "scheduled_at + INTERVAL ? SECOND <= CURRENT_TIMESTAMP(3) AS late FROM ride_requests WHERE status = 'SCHEDULED' " +
            "AND scheduled_at <= CURRENT_TIMESTAMP(3) + INTERVAL ? MINUTE ORDER BY scheduled_at LIMIT 100",
            ttl, settings.intValue("scheduled_open_minutes", 15));
        for (var r : due) {
            long id = number(r.get("id")), customerId = number(r.get("customer_id"));
            if (number(r.get("late")) == 1) {
                if (jdbc.update("UPDATE ride_requests SET status = 'EXPIRED' WHERE id = ? AND status = 'SCHEDULED'", id) > 0) {
                    events.customer(customerId, "request.closed", "requestId", id);
                    notifications.customer(customerId, NotificationType.REQUEST_EXPIRED, "requestId", id);
                }
                continue;
            }
            if (!jdbc.queryForList("SELECT 1 FROM trips WHERE active_customer = ?", customerId).isEmpty()) continue;
            int opened;
            try {
                opened = jdbc.update("UPDATE ride_requests SET status = 'OPEN', expires_at = CURRENT_TIMESTAMP(3) + INTERVAL ? SECOND " +
                    "WHERE id = ? AND status = 'SCHEDULED'", ttl, id);
            } catch (DuplicateKeyException busy) {
                continue;   // the customer has another open request
            }
            if (opened == 0) continue;
            events.customer(customerId, "request.updated", "requestId", id);
            notifications.customer(customerId, NotificationType.REQUEST_CREATED, "requestId", id);
            var near = nearbyDrivers(id);
            for (long driverId : near) events.driver(driverId, "request.new", "requestId", id);
            notifications.drivers(near, NotificationType.NEW_REQUEST, "requestId", id, "price", r.get("proposed_price"), "currency", r.get("currency"));
        }
    }

    public List<Map<String, Object>> scheduledFor(long customerId) {
        return stops.attachAll(jdbc.queryForList("SELECT " + REQUEST_COLUMNS + " FROM ride_requests r WHERE r.customer_id = ? AND r.status = 'SCHEDULED' " +
            "ORDER BY r.scheduled_at", customerId), "id");
    }

    private Parcel checkParcel(Parcel p, String callingCode) {
        if (p == null) throw ApiException.invalid("parcel is required");
        if (p.category() == null || jdbc.queryForList("SELECT 1 FROM parcel_categories WHERE `key` = ? AND enabled", p.category()).isEmpty())
            throw ApiException.invalid("parcel.category is not available");
        if (p.size() == null || !List.of("SMALL", "MEDIUM", "LARGE").contains(p.size()))
            throw ApiException.invalid("parcel.size must be SMALL, MEDIUM or LARGE");
        String description = cut(p.description(), 255), name = cut(p.recipientName(), 100);
        String phone = PhoneNumbers.normalize(p.recipientPhone(), callingCode);
        if (description == null || name == null || phone == null)
            throw ApiException.invalid("parcel needs a description, a recipient name and a recipient phone");
        return new Parcel(p.category(), p.size(), description, name, phone);
    }

    private Long byKey(long customerId, String key) {
        if (key == null) return null;
        return jdbc.queryForList("SELECT id FROM ride_requests WHERE customer_id = ? AND idempotency_key = ?",
            Long.class, customerId, key).stream().findFirst().orElse(null);
    }

    private static BigDecimal checkPrice(BigDecimal price, BigDecimal min, BigDecimal max, int decimals) {
        if (price == null) throw ApiException.invalid("price is required");
        if (price.compareTo(min) < 0 || price.compareTo(max) > 0 || price.stripTrailingZeros().scale() > decimals)
            throw new ApiException(400, "PRICE_OUT_OF_RANGE", "The price is outside the allowed range",
                Map.of("minPrice", min, "maxPrice", max));
        return price.setScale(decimals, RoundingMode.UNNECESSARY);
    }

    // Drivers who may serve a request: approved, online, recently seen, close, free, with a vehicle that fits it.
    private static final String ELIGIBLE =
        " FROM ride_requests r JOIN driver_presence p ON p.online " +
        "JOIN driver_profiles d ON d.user_id = p.driver_id AND d.status = 'APPROVED' " +
        "JOIN vehicle_types v ON v.`key` = d.vehicle_type AND ((r.service = 'RIDE' AND v.passengers AND d.seats >= r.passengers) " +
        " OR (r.service = 'PARCEL' AND v.parcels AND v.max_parcel_size + 0 >= r.parcel_size + 0)) " +
        "JOIN users u ON u.id = d.user_id AND u.status = 'ACTIVE' " +
        "WHERE r.status = 'OPEN' AND r.expires_at > CURRENT_TIMESTAMP(3) AND r.customer_id <> p.driver_id " +
        "AND p.updated_at > CURRENT_TIMESTAMP(3) - INTERVAL ? SECOND " +
        "AND r.pickup_lat BETWEEN p.lat - ? AND p.lat + ? AND r.pickup_lng BETWEEN p.lng - ? AND p.lng + ? " +
        "AND ST_Distance_Sphere(POINT(r.pickup_lng, r.pickup_lat), POINT(p.lng, p.lat)) <= ? " +
        "AND NOT EXISTS (SELECT 1 FROM trips t WHERE t.active_driver = p.driver_id) " +
        "AND NOT EXISTS (SELECT 1 FROM trips t WHERE t.driver_id = p.driver_id AND t.status = 'COMPLETED' AND t.payment_method = 'cash' AND t.cash_confirmed_at IS NULL)";

    private Object[] area(double lat) {
        int radius = settings.intValue("search_radius_m", 5000);
        double dLat = Geo.latDegrees(radius), dLng = Geo.lngDegrees(radius, lat);
        return new Object[]{settings.intValue("location_stale_seconds", 60), dLat, dLat, dLng, dLng, radius};
    }

    private List<Long> nearbyDrivers(long requestId) {
        Double lat = jdbc.queryForObject("SELECT pickup_lat FROM ride_requests WHERE id = ?", Double.class, requestId);
        Object[] a = area(lat);
        return jdbc.queryForList("SELECT p.driver_id" + ELIGIBLE + " AND r.id = ? LIMIT 100", Long.class,
            a[0], a[1], a[2], a[3], a[4], a[5], requestId);
    }

    // The open requests a driver may bid on, nearest first, each with the driver's own pending offer if any.
    public List<Map<String, Object>> requestsFor(long driverId) {
        if (ledger.overDebtLimit(driverId)) return List.of();
        var here = jdbc.queryForList("SELECT lat FROM driver_presence WHERE driver_id = ? AND online", Double.class, driverId);
        if (here.isEmpty()) return List.of();
        Object[] a = area(here.get(0));
        return stops.attachAll(jdbc.queryForList("SELECT " + REQUEST_COLUMNS + ", " +
                "ROUND(ST_Distance_Sphere(POINT(r.pickup_lng, r.pickup_lat), POINT(p.lng, p.lat))) AS metresToPickup, " +
                "(SELECT o.id FROM offers o WHERE o.request_id = r.id AND o.driver_id = p.driver_id AND o.status = 'PENDING' " +
                " AND o.expires_at > CURRENT_TIMESTAMP(3)) AS myOfferId, " +
                "(SELECT o.price FROM offers o WHERE o.request_id = r.id AND o.driver_id = p.driver_id AND o.status = 'PENDING' " +
                " AND o.expires_at > CURRENT_TIMESTAMP(3)) AS myOfferPrice, " +
                "(SELECT ROUND(AVG(g.stars), 1) FROM ratings g WHERE g.ratee_id = r.customer_id AND g.rater_role = 'DRIVER' AND NOT g.hidden) AS customerRating" +
                ELIGIBLE + " AND p.driver_id = ? ORDER BY metresToPickup LIMIT 30",
            a[0], a[1], a[2], a[3], a[4], a[5], driverId), "id");
    }

    // Offering the proposed price is how a driver accepts it. A second offer replaces the first.
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public long offer(long driverId, long requestId, BigDecimal price) {
        lockDriver(driverId);
        var request = lockOpenRequest(requestId);
        if (ledger.overDebtLimit(driverId))
            throw new ApiException(409, "DEBT_LIMIT", "Settle your commission debt to send offers");
        if (!nearbyDrivers(requestId).contains(driverId))
            throw new ApiException(409, "NOT_ELIGIBLE", "You cannot take this request now");
        int decimals = settings.activeCountry().currencyDecimals();
        BigDecimal checked = checkPrice(price, (BigDecimal) request.get("min_price"), (BigDecimal) request.get("max_price"), decimals);
        // Bidding off: the only offer is the customer's own price.
        if (!flags.enabled(com.barq.config.FeatureFlags.BIDDING)
            && checked.compareTo((BigDecimal) request.get("proposed_price")) != 0)
            throw new ApiException(409, "BIDDING_OFF", "Drivers can only accept the proposed price");
        jdbc.update("UPDATE offers SET status = 'WITHDRAWN' WHERE request_id = ? AND driver_id = ? AND status = 'PENDING'",
            requestId, driverId);
        jdbc.update("INSERT INTO offers (request_id, driver_id, price, expires_at) VALUES (?,?,?, " +
                "LEAST(CURRENT_TIMESTAMP(3) + INTERVAL ? SECOND, (SELECT expires_at FROM ride_requests WHERE id = ?)))",
            requestId, driverId, checked, settings.intValue("offer_ttl_seconds", 60), requestId);
        long offerId = jdbc.queryForObject("SELECT id FROM offers WHERE request_id = ? AND driver_id = ? AND status = 'PENDING'",
            Long.class, requestId, driverId);
        events.customer(number(request.get("customer_id")), "offer.new", "requestId", requestId, "offerId", offerId);
        notifications.customer(number(request.get("customer_id")), NotificationType.OFFER_RECEIVED,
            "requestId", requestId, "price", checked, "currency", request.get("currency"));
        return offerId;
    }

    public void withdraw(long driverId, long offerId) {
        if (jdbc.update("UPDATE offers SET status = 'WITHDRAWN' WHERE id = ? AND driver_id = ? AND status = 'PENDING'",
            offerId, driverId) == 0) return;
        var row = jdbc.queryForMap("SELECT r.customer_id, r.id FROM offers o JOIN ride_requests r ON r.id = o.request_id WHERE o.id = ?", offerId);
        events.customer(number(row.get("customer_id")), "offer.closed", "requestId", row.get("id"), "offerId", offerId);
    }

    // The customer's pending offers, cheapest first, with what is needed to choose.
    public List<Map<String, Object>> offersFor(long requestId) {
        return jdbc.queryForList(
            "SELECT o.id, o.price, o.expires_at AS expiresAt, u.full_name AS driverName, d.vehicle_make AS make, " +
            "d.vehicle_model AS model, d.vehicle_color AS color, d.plate, " +
            "(SELECT COUNT(*) FROM trips t WHERE t.driver_id = o.driver_id AND t.status = 'COMPLETED') AS completedTrips, " +
            "(SELECT ROUND(AVG(g.stars), 1) FROM ratings g WHERE g.ratee_id = o.driver_id AND g.rater_role = 'CUSTOMER' AND NOT g.hidden) AS rating, " +
            "ROUND(ST_Distance_Sphere(POINT(r.pickup_lng, r.pickup_lat), POINT(p.lng, p.lat))) AS metresToPickup " +
            "FROM offers o JOIN ride_requests r ON r.id = o.request_id JOIN users u ON u.id = o.driver_id " +
            "JOIN driver_profiles d ON d.user_id = o.driver_id LEFT JOIN driver_presence p ON p.driver_id = o.driver_id " +
            "WHERE o.request_id = ? AND o.status = 'PENDING' AND o.expires_at > CURRENT_TIMESTAMP(3) ORDER BY o.price, o.id",
            requestId);
    }

    public Map<String, Object> openRequest(long customerId) {
        return stops.attach(jdbc.queryForList("SELECT " + REQUEST_COLUMNS + " FROM ride_requests r " +
            "WHERE r.open_customer = ? AND r.expires_at > CURRENT_TIMESTAMP(3)", customerId).stream().findFirst().orElse(null), "id");
    }

    public void reject(long customerId, long offerId) {
        var rows = jdbc.queryForList("SELECT o.driver_id, o.request_id FROM offers o JOIN ride_requests r ON r.id = o.request_id " +
            "WHERE o.id = ? AND r.customer_id = ?", offerId, customerId);
        if (rows.isEmpty()) throw notFound();
        if (jdbc.update("UPDATE offers SET status = 'REJECTED' WHERE id = ? AND status = 'PENDING'", offerId) > 0)
            events.driver(number(rows.get(0).get("driver_id")), "offer.closed",
                "requestId", rows.get(0).get("request_id"), "offerId", offerId);
    }

    // The atomic step: one offer wins, the trip is created, every other offer closes.
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public long accept(long customerId, long offerId) {
        var offers = jdbc.queryForList("SELECT o.request_id, o.driver_id FROM offers o JOIN ride_requests r ON r.id = o.request_id " +
            "WHERE o.id = ? AND r.customer_id = ?", offerId, customerId);
        if (offers.isEmpty()) throw notFound();
        long requestId = number(offers.get(0).get("request_id"));
        long driverId = number(offers.get(0).get("driver_id"));

        // A retry after a lost answer gets the same trip.
        var done = jdbc.queryForList("SELECT id FROM trips WHERE offer_id = ?", Long.class, offerId);
        if (!done.isEmpty()) return done.get(0);

        lockDriver(driverId);
        var request = lockOpenRequest(requestId);
        var offer = jdbc.queryForList("SELECT price FROM offers WHERE id = ? AND status = 'PENDING' " +
            "AND expires_at > CURRENT_TIMESTAMP(3) FOR UPDATE", offerId);
        if (offer.isEmpty()) throw new ApiException(409, "OFFER_CLOSED", "This offer is no longer available");
        if (!drivers.isOnline(driverId) || ledger.overDebtLimit(driverId) || !nearbyDrivers(requestId).contains(driverId))
            throw new ApiException(409, "DRIVER_UNAVAILABLE", "This driver is no longer available");

        BigDecimal fare = (BigDecimal) offer.get(0).get("price");
        BigDecimal rate = settings.decimal("commission_rate");
        BigDecimal commission = fare.multiply(rate).setScale(settings.activeCountry().currencyDecimals(), RoundingMode.HALF_UP);
        try {
            jdbc.update("INSERT INTO trips (request_id, offer_id, customer_id, driver_id, fare, currency, commission_rate, " +
                    "commission_amount, start_code, payment_method) VALUES (?,?,?,?,?,?,?,?,?,?)",
                requestId, offerId, customerId, driverId, fare, request.get("currency"), rate, commission,
                String.format("%04d", random.nextInt(10_000)), request.get("payment_method"));
        } catch (DuplicateKeyException e) {
            throw new ApiException(409, "DRIVER_UNAVAILABLE", "This driver is no longer available");
        }
        long tripId = jdbc.queryForObject("SELECT id FROM trips WHERE offer_id = ?", Long.class, offerId);
        jdbc.update("INSERT INTO trip_events (trip_id, status, actor_user_id) VALUES (?, 'DRIVER_ASSIGNED', ?)", tripId, customerId);
        jdbc.update("UPDATE ride_requests SET status = 'ASSIGNED' WHERE id = ?", requestId);

        var losers = jdbc.queryForList("SELECT id, driver_id FROM offers WHERE request_id = ? AND status = 'PENDING' AND id <> ?",
            requestId, offerId);
        jdbc.update("UPDATE offers SET status = IF(id = ?, 'ACCEPTED', 'REJECTED') WHERE request_id = ? AND status = 'PENDING'",
            offerId, requestId);
        for (var l : losers)
            events.driver(number(l.get("driver_id")), "offer.closed", "requestId", requestId, "offerId", l.get("id"));
        // The winner's offers on other requests can no longer be honoured.
        var others = jdbc.queryForList("SELECT o.id, r.id AS requestId, r.customer_id FROM offers o " +
            "JOIN ride_requests r ON r.id = o.request_id WHERE o.driver_id = ? AND o.status = 'PENDING'", driverId);
        jdbc.update("UPDATE offers SET status = 'WITHDRAWN' WHERE driver_id = ? AND status = 'PENDING'", driverId);
        for (var o : others)
            events.customer(number(o.get("customer_id")), "offer.closed", "requestId", o.get("requestId"), "offerId", o.get("id"));
        events.driver(driverId, "trip.updated", "tripId", tripId);
        notifications.driver(driverId, NotificationType.OFFER_ACCEPTED, "tripId", tripId, "price", fare, "currency", request.get("currency"));
        notifications.customer(customerId, NotificationType.DRIVER_ASSIGNED, "tripId", tripId, "service", request.get("service"));
        return tripId;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void cancel(long customerId, long requestId) {
        var rows = jdbc.queryForList("SELECT status FROM ride_requests WHERE id = ? AND customer_id = ? FOR UPDATE",
            String.class, requestId, customerId);
        if (rows.isEmpty()) throw notFound();
        if ("ASSIGNED".equals(rows.get(0))) throw new ApiException(409, "ALREADY_ASSIGNED", "Cancel the trip instead");
        if (!"OPEN".equals(rows.get(0)) && !"SCHEDULED".equals(rows.get(0))) return;
        jdbc.update("UPDATE ride_requests SET status = 'CANCELLED' WHERE id = ?", requestId);
        for (long driverId : jdbc.queryForList("SELECT driver_id FROM offers WHERE request_id = ? AND status = 'PENDING'",
            Long.class, requestId)) {
            events.driver(driverId, "request.closed", "requestId", requestId);
            notifications.driver(driverId, NotificationType.REQUEST_CANCELLED, "requestId", requestId);
        }
        jdbc.update("UPDATE offers SET status = 'REJECTED' WHERE request_id = ? AND status = 'PENDING'", requestId);
    }

    // Deadlines are checked on every use; this only records them and tells the apps.
    @Scheduled(fixedDelay = 5000)
    public void expireDue() {
        var offers = jdbc.queryForList("SELECT o.id, o.driver_id, r.id AS requestId, r.customer_id FROM offers o " +
            "JOIN ride_requests r ON r.id = o.request_id WHERE o.status = 'PENDING' AND o.expires_at <= CURRENT_TIMESTAMP(3)");
        for (var o : offers) {
            if (jdbc.update("UPDATE offers SET status = 'EXPIRED' WHERE id = ? AND status = 'PENDING'", o.get("id")) == 0) continue;
            events.driver(number(o.get("driver_id")), "offer.closed", "requestId", o.get("requestId"), "offerId", o.get("id"));
            notifications.driver(number(o.get("driver_id")), NotificationType.OFFER_EXPIRED, "requestId", o.get("requestId"));
            events.customer(number(o.get("customer_id")), "offer.closed", "requestId", o.get("requestId"), "offerId", o.get("id"));
        }
        var requests = jdbc.queryForList("SELECT id, customer_id FROM ride_requests " +
            "WHERE status = 'OPEN' AND expires_at <= CURRENT_TIMESTAMP(3)");
        for (var r : requests) {
            if (jdbc.update("UPDATE ride_requests SET status = 'EXPIRED' WHERE id = ? AND status = 'OPEN'", r.get("id")) == 0) continue;
            events.customer(number(r.get("customer_id")), "request.closed", "requestId", r.get("id"));
            notifications.customer(number(r.get("customer_id")), NotificationType.REQUEST_EXPIRED, "requestId", r.get("id"));
        }
    }

    private Map<String, Object> lockOpenRequest(long requestId) {
        var rows = jdbc.queryForList("SELECT customer_id, currency, min_price, max_price, proposed_price, payment_method, service FROM ride_requests " +
            "WHERE id = ? AND status = 'OPEN' AND expires_at > CURRENT_TIMESTAMP(3) FOR UPDATE", requestId);
        if (rows.isEmpty()) throw new ApiException(409, "REQUEST_CLOSED", "This request is no longer open");
        return rows.get(0);
    }

    private void lockDriver(long driverId) {
        if (jdbc.queryForList("SELECT user_id FROM driver_profiles WHERE user_id = ? FOR UPDATE", driverId).isEmpty())
            throw new ApiException(403, "NOT_APPROVED", "Your account is not approved yet");
    }

    private static ApiException notFound() {
        return new ApiException(404, "NOT_FOUND", "Not found");
    }

    private static long number(Object o) {
        return ((Number) o).longValue();
    }

    private static String cut(String s, int max) {
        if (s == null || s.isBlank()) return null;
        String v = s.trim();
        return v.length() > max ? v.substring(0, max) : v;
    }
}
