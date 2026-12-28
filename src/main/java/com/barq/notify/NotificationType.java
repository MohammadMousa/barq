package com.barq.notify;

// What a user is told. Those with a text are also pushed to the phone; the rest only appear in the app's list.
// The apps write their own wording from the type and data; these texts are for the push message.
public enum NotificationType {
    REQUEST_CREATED,
    OFFER_RECEIVED("You have a new offer: {price} {currency}.", "لديك عرض جديد: {price} {currency}."),
    REQUEST_EXPIRED("Your request expired without a driver.", "انتهت مهلة طلبك دون سائق."),
    DRIVER_ASSIGNED,
    DRIVER_APPROACHING("Your driver is almost at the pickup point.", "أوشك السائق على الوصول إلى نقطة الانطلاق."),
    DRIVER_ARRIVED("Your driver has arrived.", "وصل السائق."),
    TRIP_STARTED,
    TRIP_COMPLETED,
    TRIP_CANCELLED("The trip was cancelled.", "تم إلغاء الرحلة."),
    PAYMENT_CONFIRMED,
    NEW_REQUEST("New request nearby: {price} {currency}.", "طلب جديد بالقرب منك: {price} {currency}."),
    OFFER_ACCEPTED("Your offer of {price} {currency} was accepted.", "تم قبول عرضك: {price} {currency}."),
    OFFER_EXPIRED,
    REQUEST_CANCELLED,
    SETTLEMENT_RECORDED("Your payment of {amount} {currency} was recorded.", "تم تسجيل دفعتك: {amount} {currency}."),
    PAYOUT_RECORDED("A payout to you was recorded: {amount} {currency}.", "تم تسجيل دفعة لك: {amount} {currency}."),
    BALANCE_ADJUSTED("Your balance was corrected by {amount} {currency}.", "تم تعديل رصيدك بمقدار {amount} {currency}."),
    REFUNDED("A refund of {amount} {currency} was issued to you.", "تم رد مبلغ {amount} {currency} إليك."),
    DEBT_LIMIT("Your commission debt is over the limit. Settle it to receive requests.",
        "تجاوز دين العمولة الحد المسموح. سدده لتستقبل الطلبات."),
    ACCOUNT_APPROVED("Your driver account is approved.", "تم اعتماد حسابك كسائق."),
    ACCOUNT_NEEDS_INFO("We need more information to approve your driver account. Open the app.",
        "نحتاج إلى معلومات إضافية لاعتماد حسابك. افتح التطبيق."),
    ACCOUNT_REJECTED("Your driver account was not approved.", "لم يتم اعتماد حسابك كسائق."),
    DOCUMENT_APPROVED("Your {documentType} document was approved.", "تم اعتماد مستندك: {documentType}."),
    DOCUMENT_REJECTED("Your {documentType} document was not accepted. Upload it again.", "لم يتم قبول مستندك: {documentType}. ارفعه مرة أخرى."),
    DOCUMENT_EXPIRING("Your {documentType} document expires on {date}. Upload a new one.",
        "ينتهي مستندك {documentType} بتاريخ {date}. ارفع مستندًا جديدًا."),
    DOCUMENT_EXPIRED("Your {documentType} document has expired. Upload a new one to keep working.",
        "انتهت صلاحية مستندك: {documentType}. ارفع مستندًا جديدًا لتواصل العمل."),
    ACCOUNT_SUSPENDED("Your driver account is suspended.", "تم إيقاف حسابك كسائق.");

    private final String en;
    private final String ar;

    NotificationType() {
        this(null, null);
    }

    NotificationType(String en, String ar) {
        this.en = en;
        this.ar = ar;
    }

    public boolean pushed() {
        return en != null;
    }

    String text(String language) {
        return "ar".equals(language) ? ar : en;
    }
}
