package com.barq.rating;

import com.barq.auth.Role;
import com.barq.auth.SessionService;
import com.barq.common.ApiException;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
public class RatingController {

    public record RatingBody(Integer stars, String review) {}

    public record HiddenBody(Boolean hidden) {}

    private final SessionService sessions;
    private final RatingService ratings;

    public RatingController(SessionService sessions, RatingService ratings) {
        this.sessions = sessions;
        this.ratings = ratings;
    }

    @PostMapping("/customer/trips/{id}/rating")
    public void rateDriver(@RequestHeader(value = "Authorization", required = false) String auth, @PathVariable long id,
                           @RequestBody RatingBody body) {
        ratings.rate(sessions.require(auth, Role.CUSTOMER).userId(), Role.CUSTOMER, id, body.stars(), body.review());
    }

    @PostMapping("/driver/trips/{id}/rating")
    public void rateCustomer(@RequestHeader(value = "Authorization", required = false) String auth, @PathVariable long id,
                             @RequestBody RatingBody body) {
        ratings.rate(sessions.require(auth, Role.DRIVER).userId(), Role.DRIVER, id, body.stars(), body.review());
    }

    @PostMapping("/admin/ratings/{id}/visibility")
    public void visibility(@RequestHeader(value = "Authorization", required = false) String auth, @PathVariable long id,
                           @RequestBody HiddenBody body) {
        long admin = sessions.require(auth, Role.ADMIN).userId();
        if (body.hidden() == null) throw ApiException.invalid("hidden is required");
        ratings.setHidden(admin, id, body.hidden());
    }
}
