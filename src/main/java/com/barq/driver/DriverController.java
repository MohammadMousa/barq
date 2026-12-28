package com.barq.driver;

import com.barq.payment.PaymentService;
import com.barq.rating.RatingService;
import com.barq.notify.NotificationService;
import com.barq.auth.Role;
import com.barq.auth.SessionService;
import com.barq.common.ApiException;
import com.barq.common.Deadlocks;
import com.barq.ledger.LedgerService;
import com.barq.ride.MarketplaceService;
import com.barq.ride.TripService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/driver")
public class DriverController {

    public record Availability(Boolean online, Double lat, Double lng, Double accuracy, Double heading) {}

    public record OfferBody(BigDecimal price) {}

    public record StartBody(String code) {}

    private final SessionService sessions;
    private final DriverService drivers;
    private final MarketplaceService market;
    private final TripService trips;
    private final LedgerService ledger;
    private final DocumentService documents;
    private final RatingService ratings;
    private final NotificationService notifications;
    private final PaymentService payments;

    public DriverController(SessionService sessions, DriverService drivers, MarketplaceService market,
                            TripService trips, LedgerService ledger, DocumentService documents,
                            RatingService ratings, NotificationService notifications, PaymentService payments) {
        this.payments = payments;
        this.ratings = ratings;
        this.notifications = notifications;
        this.documents = documents;
        this.sessions = sessions;
        this.drivers = drivers;
        this.market = market;
        this.trips = trips;
        this.ledger = ledger;
    }

    private long driver(String auth) {
        return sessions.require(auth, Role.DRIVER).userId();
    }

    @GetMapping("/current")
    public Map<String, Object> current(@RequestHeader(value = "Authorization", required = false) String auth) {
        long id = driver(auth);
        Map<String, Object> state = new LinkedHashMap<>();
        var trip = trips.currentForDriver(id);
        state.put("profile", drivers.profile(id));
        state.put("documents", documents.list(id));
        state.put("online", drivers.isOnline(id));
        state.put("blocked", ledger.overDebtLimit(id));
        state.put("trip", trip);
        state.put("today", trips.todayForDriver(id));
        state.put("awaitingPayment", payments.awaitedByDriver(id));
        state.put("requests", trip == null ? market.requestsFor(id) : List.of());
        state.put("rating", ratings.summary(id, Role.DRIVER));
        state.put("toRate", ratings.awaiting(id, Role.DRIVER));
        state.put("unread", notifications.unread(id, Role.DRIVER));
        return state;
    }

    @PutMapping("/vehicle")
    public Map<String, Object> vehicle(@RequestHeader(value = "Authorization", required = false) String auth,
                                       @RequestBody DriverService.Vehicle body) {
        return drivers.saveVehicle(driver(auth), body);
    }

    @PostMapping("/documents/{type}")
    public List<Map<String, Object>> upload(@RequestHeader(value = "Authorization", required = false) String auth,
                                            @PathVariable String type, @RequestParam("file") MultipartFile file) throws IOException {
        long id = driver(auth);
        documents.upload(id, type, file.getBytes());
        return documents.list(id);
    }

    @GetMapping("/documents/{id}/content")
    public ResponseEntity<byte[]> document(@RequestHeader(value = "Authorization", required = false) String auth, @PathVariable long id) {
        return documents.content(id, driver(auth));
    }

    @PutMapping("/availability")
    public void availability(@RequestHeader(value = "Authorization", required = false) String auth,
                             @RequestBody Availability body) {
        long id = driver(auth);
        if (body.online() == null) throw ApiException.invalid("online is required");
        drivers.setOnline(id, body.online(), body.lat() == null ? null
            : new DriverService.Location(body.lat(), body.lng(), body.accuracy(), body.heading()));
    }

    @PutMapping("/location")
    public void location(@RequestHeader(value = "Authorization", required = false) String auth,
                         @RequestBody DriverService.Location body) {
        drivers.move(driver(auth), body);
    }

    @PostMapping("/requests/{id}/offers")
    public Map<String, Object> offer(@RequestHeader(value = "Authorization", required = false) String auth,
                                     @PathVariable long id, @RequestBody OfferBody body) {
        long driverId = driver(auth);
        return Map.of("offerId", Deadlocks.retry(() -> market.offer(driverId, id, body.price())));
    }

    @PostMapping("/offers/{id}/withdraw")
    public void withdraw(@RequestHeader(value = "Authorization", required = false) String auth, @PathVariable long id) {
        market.withdraw(driver(auth), id);
    }

    @GetMapping("/trips")
    public List<Map<String, Object>> history(@RequestHeader(value = "Authorization", required = false) String auth) {
        return trips.historyForDriver(driver(auth));
    }

    @PostMapping("/trips/{id}/stops/{position}/reached")
    public Map<String, Object> stopReached(@RequestHeader(value = "Authorization", required = false) String auth,
                                           @PathVariable long id, @PathVariable int position) {
        long driverId = driver(auth);
        trips.stopReached(driverId, id, position);
        return trips.forDriver(driverId, id);
    }

    @PostMapping("/trips/{id}/{action}")
    public Map<String, Object> act(@RequestHeader(value = "Authorization", required = false) String auth,
                                   @PathVariable long id, @PathVariable String action,
                                   @RequestBody(required = false) StartBody body) {
        long driverId = driver(auth);
        switch (action) {
            case "en-route" -> trips.enRoute(driverId, id);
            case "arrived" -> trips.arrived(driverId, id);
            case "start" -> trips.start(driverId, id, body == null ? null : body.code());
            case "complete" -> trips.complete(driverId, id, body == null ? null : body.code());
            case "confirm-cash" -> trips.confirmCash(driverId, id);
            case "cancel" -> trips.cancel(driverId, id, true);
            default -> throw new ApiException(404, "NOT_FOUND", "Unknown action");
        }
        return trips.forDriver(driverId, id);
    }

    @GetMapping("/wallet")
    public Map<String, Object> wallet(@RequestHeader(value = "Authorization", required = false) String auth) {
        return ledger.wallet(driver(auth));
    }
}
