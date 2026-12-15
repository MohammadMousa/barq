package com.barq.common;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PhoneNumbersTest {

    @Test
    void localAndInternationalFormsGiveTheSameNumber() {
        for (String raw : new String[]{"0501234567", "501234567", "+966 50 123 4567", "00966501234567", "966501234567"})
            assertEquals("+966501234567", PhoneNumbers.normalize(raw, "966"), raw);
        assertEquals("+201001234567", PhoneNumbers.normalize("0100 123-4567", "20"));
        assertEquals("+213551234567", PhoneNumbers.normalize("+213 551 23 45 67", "966"));
    }

    @Test
    void blankIsNullAndNonsenseIsRefused() {
        assertNull(PhoneNumbers.normalize("  ", "966"));
        assertNull(PhoneNumbers.normalize(null, "966"));
        assertThrows(ApiException.class, () -> PhoneNumbers.normalize("abc", "966"));
        assertThrows(ApiException.class, () -> PhoneNumbers.normalize("+12", "966"));
    }
}
