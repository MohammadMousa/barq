package com.barq.common;

public final class PhoneNumbers {

    private PhoneNumbers() {}

    // Returns +<country><number>, or null when blank. A number without + or 00 is read as local to callingCode.
    public static String normalize(String raw, String callingCode) {
        if (raw == null || raw.isBlank()) return null;
        String v = raw.trim().replaceAll("[\\s\\-().]", "");
        if (v.startsWith("+")) v = v.substring(1);
        else if (v.startsWith("00")) v = v.substring(2);
        else if (v.startsWith("0")) v = callingCode + v.substring(1);
        else if (!v.startsWith(callingCode)) v = callingCode + v;
        if (!v.matches("[1-9][0-9]{7,14}")) throw new ApiException(400, "PHONE_INVALID", "That phone number is not valid");
        return "+" + v;
    }
}
