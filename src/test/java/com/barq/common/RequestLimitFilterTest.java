package com.barq.common;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.*;

class RequestLimitFilterTest {

    int hit(RequestLimitFilter filter, String path, String ip, String auth) throws Exception {
        var request = new MockHttpServletRequest("GET", path);
        request.setRequestURI(path);
        request.setRemoteAddr(ip);
        if (auth != null) request.addHeader("Authorization", auth);
        var response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response.getStatus();
    }

    @Test
    void sharedTripLinksAreLimitedPerAddress() throws Exception {
        var filter = new RequestLimitFilter(true, 3, 100);
        for (int i = 0; i < 3; i++) assertEquals(200, hit(filter, "/api/public/trips/abc", "1.1.1.1", null));
        assertEquals(429, hit(filter, "/api/public/trips/abc", "1.1.1.1", null));
        assertEquals(429, hit(filter, "/api/public/track/abc", "1.1.1.1", null), "the page counts too");
        assertEquals(200, hit(filter, "/api/public/trips/abc", "2.2.2.2", null), "another address is not affected");
    }

    @Test
    void signedInCallsAndWebhooksAreNotCountedButAnonymousOnesAre() throws Exception {
        var filter = new RequestLimitFilter(true, 60, 2);
        for (int i = 0; i < 10; i++) {
            assertEquals(200, hit(filter, "/api/customer/current", "3.3.3.3", "Bearer x"));
            assertEquals(200, hit(filter, "/api/payments/webhooks/stripe", "3.3.3.3", null));
        }
        assertEquals(200, hit(filter, "/api/public/config", "3.3.3.3", null));
        assertEquals(200, hit(filter, "/api/public/config", "3.3.3.3", null));
        assertEquals(429, hit(filter, "/api/public/config", "3.3.3.3", null));
    }

    @Test
    void itCanBeSwitchedOff() throws Exception {
        var filter = new RequestLimitFilter(false, 1, 1);
        for (int i = 0; i < 5; i++) assertEquals(200, hit(filter, "/api/public/trips/abc", "4.4.4.4", null));
    }
}
