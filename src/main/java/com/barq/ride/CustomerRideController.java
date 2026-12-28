package com.barq.ride;

import com.barq.payment.PaymentService;
import com.barq.rating.RatingService;
import com.barq.notify.NotificationService;
import com.barq.auth.Role;
import com.barq.auth.SessionService;
import com.barq.common.Deadlocks;
import com.barq.common.Geo;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/customer")
public class CustomerRideController {

    public record EstimateRequest(Geo.Point pickup, Geo.Point dropoff, List<RequestStops.Stop> stops) {}

    private final SessionService sessions;
    private final MarketplaceService market;
    private final TripService trips;

    private final RatingService ratings;
    private final NotificationService notifications;
    private final PaymentService payments;

    public CustomerRideController(SessionService sessions, MarketplaceService market, TripService trips,
                                  RatingService ratings, NotificationService notifications, PaymentService payments) {
        this.payments = payments;
        this.ratings = ratings;
        this.notifications = notifications;
        this.sessions = sessions;
        this.market = market;
        this.trips = trips;
    }

    private long customer(String auth) {
        return sessions.require(auth, Role.CUSTOMER).userId();
    }

    // Everything the app needs to redraw itself, after a start or a reconnection.
    @GetMapping("/current")
    public Map<String, Object> current(@RequestHeader(value = "Authorization", required = false) String auth) {
        long id = customer(auth);
        Map<String, Object> state = new LinkedHashMap<>();
        var request = market.openRequest(id);
        state.put("request", request);
        state.put("offers", request == null ? List.of() : market.offersFor(((Number) request.get("id")).longValue()));
        state.put("scheduled", market.scheduledFor(id));
        state.put("trip", trips.runningForCustomer(id));
        state.put("unpaid", payments.unpaidByCustomer(id));
        state.put("toRate", ratings.awaiting(id, Role.CUSTOMER));
        state.put("unread", notifications.unread(id, Role.CUSTOMER));
        return state;
    }

    @PostMapping("/estimate")
    public Map<String, Object> estimate(@RequestHeader(value = "Authorization", required = false) String auth,
                                        @RequestBody EstimateRequest body) {
        customer(auth);
        return market.estimate(body.pickup(), body.dropoff(), body.stops());
    }

    @PostMapping("/requests")
    public Map<String, Object> create(@RequestHeader(value = "Authorization", required = false) String auth,
                                      @RequestHeader(value = "Idempotency-Key", required = false) String key,
                                      @RequestBody MarketplaceService.NewRequest body) {
        return Map.of("requestId", market.create(customer(auth), body, key));
    }

    @PostMapping("/requests/{id}/cancel")
    public void cancelRequest(@RequestHeader(value = "Authorization", required = false) String auth, @PathVariable long id) {
        long customerId = customer(auth);
        Deadlocks.retry(() -> {
            market.cancel(customerId, id);
            return null;
        });
    }

    @PostMapping("/offers/{id}/accept")
    public Map<String, Object> accept(@RequestHeader(value = "Authorization", required = false) String auth, @PathVariable long id) {
        long customerId = customer(auth);
        return trips.forCustomer(customerId, Deadlocks.retry(() -> market.accept(customerId, id)));
    }

    @PostMapping("/offers/{id}/reject")
    public void reject(@RequestHeader(value = "Authorization", required = false) String auth, @PathVariable long id) {
        market.reject(customer(auth), id);
    }

    @GetMapping("/trips")
    public List<Map<String, Object>> history(@RequestHeader(value = "Authorization", required = false) String auth) {
        return trips.historyForCustomer(customer(auth));
    }

    @GetMapping("/trips/{id}")
    public Map<String, Object> trip(@RequestHeader(value = "Authorization", required = false) String auth, @PathVariable long id) {
        return trips.forCustomer(customer(auth), id);
    }

    @PostMapping("/trips/{id}/cancel")
    public Map<String, Object> cancelTrip(@RequestHeader(value = "Authorization", required = false) String auth, @PathVariable long id) {
        long customerId = customer(auth);
        trips.cancel(customerId, id, false);
        return trips.forCustomer(customerId, id);
    }
}
