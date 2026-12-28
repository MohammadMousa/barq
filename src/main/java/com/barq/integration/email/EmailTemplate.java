package com.barq.integration.email;

// Every email Barq sends, in both languages. {name} placeholders are filled from the values given to EmailService.
public enum EmailTemplate {

    REFUND_NEEDS_ATTENTION(
        "Barq: a refund needs your attention",
        "Refund {refundId} of {amount} {currency} (payment {paymentId}): the payment provider did not answer. "
            + "Check the provider's dashboard, then mark the refund as made or not made in the dashboard.",
        "برق: استرداد يحتاج إلى انتباهك",
        "الاسترداد {refundId} بمبلغ {amount} {currency} (الدفعة {paymentId}): لم يردّ مزود الدفع. "
            + "تحقق من لوحة المزود ثم حدد في لوحة التحكم أن الاسترداد تم أو لم يتم."),

    SOS_ALERT(
        "Barq SOS: someone asked for help",
        "Alert {alertId}: the {who} on trip {tripId} pressed the SOS button. Position: {where}. "
            + "Call them and the other person on the trip now, then close the alert in the dashboard.",
        "برق SOS: طلب أحدهم المساعدة",
        "التنبيه {alertId}: ضغط {whoAr} في الرحلة {tripId} على زر الطوارئ. الموقع: {where}. "
            + "اتصل به وبالطرف الآخر في الرحلة الآن ثم أغلق التنبيه من لوحة التحكم."),

    TEST(
        "Barq: test email",
        "This is a test email from Barq. If you can read it, email delivery works.",
        "برق: رسالة تجريبية",
        "هذه رسالة تجريبية من برق. إذا قرأتها فإن إرسال البريد يعمل.");

    private final String subjectEn, bodyEn, subjectAr, bodyAr;

    EmailTemplate(String subjectEn, String bodyEn, String subjectAr, String bodyAr) {
        this.subjectEn = subjectEn;
        this.bodyEn = bodyEn;
        this.subjectAr = subjectAr;
        this.bodyAr = bodyAr;
    }

    String subject(String language) {
        return "ar".equals(language) ? subjectAr : subjectEn;
    }

    String body(String language) {
        return "ar".equals(language) ? bodyAr : bodyEn;
    }
}
