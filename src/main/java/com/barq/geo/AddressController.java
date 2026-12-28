package com.barq.geo;

import com.barq.auth.Role;
import com.barq.auth.SessionService;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
public class AddressController {

    private final SessionService sessions;
    private final Maps maps;

    public AddressController(SessionService sessions, Maps maps) {
        this.sessions = sessions;
        this.maps = maps;
    }

    @GetMapping("/api/customer/addresses")
    public List<MapsProvider.Place> search(@RequestHeader(value = "Authorization", required = false) String auth,
                                            @RequestParam String q, @RequestParam(required = false) String language) {
        sessions.require(auth, Role.CUSTOMER);
        return maps.search(q, language);
    }
}
