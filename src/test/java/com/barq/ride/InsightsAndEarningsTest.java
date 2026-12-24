package com.barq.ride;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

// The owner's insights, the driver's earnings and the audit log's fields. Reuses the helpers of the ride tests.
class InsightsAndEarningsTest extends RideFlowTestSupport {

    @Test
    void insightsEarningsAndAuditHaveTheirFields() {
        var admin = admin();
        var insights = ok("GET", "/api/admin/insights", admin, null);
        for (String list : new String[]{"peakHours", "paymentMethods", "topDrivers", "cancellationReasons", "commissionByWeek"})
            assertTrue(insights.path(list).isArray(), list);
        assertEquals("SAR", insights.path("currency").asText());

        var driver = onlineDriver();
        var earnings = ok("GET", "/api/driver/earnings?range=week", driver, null);
        assertEquals(7, earnings.path("days").size());
        assertEquals(0, earnings.path("today").path("trips").asInt());
        assertEquals(30, ok("GET", "/api/driver/earnings?range=month", driver, null).path("days").size());

        // Approving the driver (above) is in the log as a code about a person, not as a sentence.
        var entry = ok("GET", "/api/admin/audit", admin, null).get(0);
        assertEquals("DRIVER_APPROVED", entry.path("action").asText());
        assertEquals("DRIVER", entry.path("subjectType").asText());
        assertEquals(driver.id(), entry.path("subjectId").asLong());
        assertTrue(entry.path("details").isNull());
    }

    @Test
    void weeklyCommissionAddsUpToTheOverviewsCommissionRevenue() {
        var admin = admin();
        var customer = person(com.barq.auth.Role.CUSTOMER);
        var driver = onlineDriver();
        long trip = ok("POST", "/api/customer/offers/" + offer(driver, request(customer), 30) + "/accept", customer, null).path("id").asLong();
        drive(customer, driver, trip);

        String from = java.time.LocalDate.now().minusDays(30).toString(), to = java.time.LocalDate.now().toString();
        var weeks = ok("GET", "/api/admin/insights?from=" + from + "&to=" + to, admin, null).path("commissionByWeek");
        java.math.BigDecimal sum = java.math.BigDecimal.ZERO;
        for (var w : weeks) {
            sum = sum.add(w.path("commission").decimalValue());
            assertTrue(w.path("weekStart").asText().compareTo(from) >= 0, "weeks stay inside the range");
        }
        var overview = ok("GET", "/api/admin/overview?from=" + from + "&to=" + to, admin, null).path("commissionRevenue").decimalValue();
        assertTrue(overview.signum() > 0);
        assertEquals(0, overview.compareTo(sum));
    }
}
