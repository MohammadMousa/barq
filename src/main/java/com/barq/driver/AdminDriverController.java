package com.barq.driver;

import com.barq.rating.RatingService;
import com.barq.auth.Role;
import com.barq.auth.SessionService;
import com.barq.common.ApiException;
import com.barq.ledger.LedgerService;
import com.barq.ride.TripService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/admin")
public class AdminDriverController {

    public record StatusBody(String status, String note) {}

    public record ReviewBody(String status, String note, String expiresOn) {}

    public record SettlementBody(BigDecimal amount, String note, String idempotencyKey) {}

    private final SessionService sessions;
    private final DriverService drivers;
    private final DocumentService documents;
    private final LedgerService ledger;
    private final TripService trips;
    private final RatingService ratings;

    public AdminDriverController(SessionService sessions, DriverService drivers, DocumentService documents,
                                 LedgerService ledger, TripService trips, RatingService ratings) {
        this.ratings = ratings;
        this.sessions = sessions;
        this.drivers = drivers;
        this.documents = documents;
        this.ledger = ledger;
        this.trips = trips;
    }

    private long admin(String auth) {
        return sessions.require(auth, Role.ADMIN).userId();
    }

    @GetMapping("/drivers")
    public List<Map<String, Object>> list(@RequestHeader(value = "Authorization", required = false) String auth,
                                          @RequestParam(required = false) String status,
                                          @RequestParam(required = false) String search) {
        admin(auth);
        return drivers.list(status, search);
    }

    @GetMapping("/drivers/{id}")
    public Map<String, Object> detail(@RequestHeader(value = "Authorization", required = false) String auth, @PathVariable long id) {
        admin(auth);
        var profile = drivers.profile(id);
        if (profile == null) throw new ApiException(404, "NOT_FOUND", "No such driver");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("profile", profile);
        out.put("documents", documents.list(id));
        out.put("wallet", ledger.wallet(id));
        out.put("trips", trips.historyForDriver(id));
        out.put("rating", ratings.summary(id, Role.DRIVER));
        out.put("ratings", ratings.received(id, Role.DRIVER));
        return out;
    }

    @PostMapping("/drivers/{id}/status")
    public Map<String, Object> status(@RequestHeader(value = "Authorization", required = false) String auth,
                                      @PathVariable long id, @RequestBody StatusBody body) {
        return drivers.setStatus(admin(auth), id, body.status(), body.note());
    }

    @GetMapping("/drivers/{id}/wallet")
    public Map<String, Object> wallet(@RequestHeader(value = "Authorization", required = false) String auth, @PathVariable long id) {
        admin(auth);
        return ledger.wallet(id);
    }

    @PostMapping("/drivers/{id}/settlements")
    public Map<String, Object> settle(@RequestHeader(value = "Authorization", required = false) String auth,
                                      @PathVariable long id, @RequestBody SettlementBody body) {
        return ledger.settle(admin(auth), id, body.amount(), body.note(), body.idempotencyKey());
    }

    @PostMapping("/drivers/{id}/adjustments")
    public Map<String, Object> adjust(@RequestHeader(value = "Authorization", required = false) String auth,
                                      @PathVariable long id, @RequestBody SettlementBody body) {
        return ledger.adjust(admin(auth), id, body.amount(), body.note(), body.idempotencyKey());
    }

    @PostMapping("/drivers/{id}/payouts")
    public Map<String, Object> payout(@RequestHeader(value = "Authorization", required = false) String auth,
                                      @PathVariable long id, @RequestBody SettlementBody body) {
        return ledger.payout(admin(auth), id, body.amount(), body.note(), body.idempotencyKey());
    }

    @GetMapping("/documents/{id}/content")
    public ResponseEntity<byte[]> document(@RequestHeader(value = "Authorization", required = false) String auth, @PathVariable long id) {
        admin(auth);
        return documents.content(id, null);
    }

    @PostMapping("/documents/{id}/review")
    public void review(@RequestHeader(value = "Authorization", required = false) String auth, @PathVariable long id,
                       @RequestBody ReviewBody body) {
        documents.review(admin(auth), id, body.status(), body.note(), body.expiresOn());
    }
}
