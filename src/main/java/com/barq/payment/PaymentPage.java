package com.barq.payment;

// The small web pages around a payment: the page a customer comes back to from a gateway. One language, right to left
// for Arabic, the apps' identity (the client app's electric indigo, the spark-yellow bolt, Readex Pro and IBM Plex Sans Arabic served by this server), and dark mode.
public final class PaymentPage {

    private PaymentPage() {}

    public static String shell(String language, String body) {
        boolean ar = "ar".equals(language);
        return "<!doctype html><html lang=" + (ar ? "ar" : "en") + " dir=" + (ar ? "rtl" : "ltr") + "><meta charset=utf-8>" +
            "<meta name=viewport content='width=device-width,initial-scale=1'><title>Barq</title><style>" +
            "@font-face{font-family:Plex;font-weight:400;src:url(/fonts/IBMPlexSansArabic-Regular.ttf)}" +
            "@font-face{font-family:Plex;font-weight:600;src:url(/fonts/IBMPlexSansArabic-SemiBold.ttf)}" +
            "@font-face{font-family:Readex;font-weight:700;src:url(/fonts/ReadexPro-Bold.ttf)}" +
            ":root{--bg:#f5f4ff;--card:#fff;--ink:#17133a;--sub:#625e86;--line:#e2dff5;--brand:#4a32e0;--on:#fff;--soft:#ece9ff;--ok:#177a52;--bad:#b3382c;--spark:#ffc531}" +
            "@media(prefers-color-scheme:dark){:root{--bg:#100d24;--card:#1b1736;--ink:#f1efff;--sub:#a9a4cf;--line:#2f2a55;--brand:#9c8bff;--on:#170c55;--soft:#2a2455;--ok:#5fd3a2;--bad:#ff8b7e}}" +
            "input[type=radio]{accent-color:var(--brand)}*{box-sizing:border-box}body{margin:0;min-height:100vh;background:var(--bg);color:var(--ink);font-family:Plex,system-ui,sans-serif;padding:20px}" +
            ".brand{display:flex;align-items:center;justify-content:center;gap:10px;color:var(--ink);font-family:Readex,Plex,sans-serif;font-weight:700;font-size:26px;margin:8px 0 18px}" +
            ".card{max-width:420px;margin:0 auto;background:var(--card);border-radius:28px;padding:26px;box-shadow:0 6px 24px #17133a1f;text-align:center}" +
            ".amt{font-family:Readex,Plex,sans-serif;font-size:44px;font-weight:700}.amt small{font-size:18px;color:var(--sub)}.sub{color:var(--sub);margin:4px 0 18px}" +
            ".icon{width:72px;height:72px;border-radius:50%;margin:0 auto 14px;display:flex;align-items:center;justify-content:center;font-size:38px;color:#fff}" +
            ".ok{background:var(--ok)}.bad{background:var(--bad)}h2{margin:0 0 6px;font-family:Readex,Plex,sans-serif}" +
            "label.b{display:flex;gap:10px;align-items:center;background:var(--soft);border:2px solid transparent;border-radius:20px;padding:14px;margin:8px 0;text-align:start}label.b:has(input:checked){border-color:var(--brand)}" +
            "label.f{display:block;margin:12px 0;font-size:14px;color:var(--sub);text-align:start}" +
            "label.f input{display:block;width:100%;margin-top:4px;padding:12px 14px;border:1px solid var(--line);border-radius:16px;font:inherit;font-size:16px;background:transparent;color:var(--ink)}" +
            ".row{display:flex;gap:12px}.row label{flex:1}" +
            "button,a.btn{display:block;width:100%;margin-top:16px;min-height:52px;padding:14px;border:0;border-radius:99px;background:var(--brand);color:var(--on);font:inherit;font-size:18px;font-weight:600;text-decoration:none;cursor:pointer}" +
            "button:focus-visible,a:focus-visible,input:focus-visible{outline:3px solid var(--spark);outline-offset:2px}@media(prefers-reduced-motion:reduce){*{animation:none!important;transition:none!important}}" +
            "a.link{display:block;margin-top:14px;color:var(--sub);text-decoration:none}" +
            "</style><body><div class=brand><svg width=32 height=32 viewBox='0 0 32 32'><rect width=32 height=32 rx=9 fill='#ffc531'/><path d='M19 3 8 18h7l-3 11 12-16h-7z' fill='#17133a'/></svg>" +
            (ar ? "برق" : "Barq") + "</div><div class=card>" + body + "</div>";
    }

    // Where the gateway sends the customer's browser afterwards.
    public static String result(String language, boolean paid) {
        boolean ar = "ar".equals(language);
        String title = paid ? (ar ? "تم استلام الدفعة" : "Payment received") : (ar ? "لم يكتمل الدفع" : "Payment not completed");
        String text = paid ? (ar ? "شكراً لك. تم تأكيد الدفع لرحلتك." : "Thank you. Your trip is paid.")
                           : (ar ? "لم يتم خصم أي مبلغ. يمكنك المحاولة مرة أخرى من التطبيق." : "You were not charged. You can try again from the app.");
        return shell(language, "<div class='icon " + (paid ? "ok'>&#10003;" : "bad'>&#10005;") + "</div><h2>" + title + "</h2><p class=sub>" + text +
            "</p><a class=btn href='#' onclick='window.close();history.back();return false'>" + (ar ? "العودة إلى التطبيق" : "Return to the app") + "</a>");
    }
}
