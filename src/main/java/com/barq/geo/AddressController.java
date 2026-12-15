package com.barq.geo;

import com.barq.auth.Role;
import com.barq.auth.SessionService;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
public class AddressController {

    private final SessionService sessions;
    private final AddressSearch addresses;

    public AddressController(SessionService sessions, AddressSearch addresses) {
        this.sessions = sessions;
        this.addresses = addresses;
    }

    @GetMapping("/api/customer/addresses")
    public List<AddressSearch.Place> search(@RequestHeader(value = "Authorization", required = false) String auth,
                                            @RequestParam String q, @RequestParam(required = false) String language) {
        sessions.require(auth, Role.CUSTOMER);
        return addresses.search(q, language);
    }
}
