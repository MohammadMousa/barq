package com.barq.safety;

// The page a shared trip link opens: no account, no map tiles, one request every ten seconds. All text is set with
// textContent, so nothing the server returns can become markup.
final class TrackingPage {

    private TrackingPage() {}

    static String html(String token, boolean arabic) {
        String[] t = arabic
            ? new String[]{"متابعة الرحلة", "السائق", "المركبة", "اللوحة", "الوجهة", "آخر موقع", "افتح الموقع على الخريطة",
                "الحالة", "انتهى هذا الرابط", "تحديث كل ١٠ ثوانٍ",
                "تم تعيين السائق", "السائق في الطريق", "وصل السائق", "الرحلة جارية", "اكتملت الرحلة", "أُلغيت الرحلة"}
            : new String[]{"Follow the trip", "Driver", "Vehicle", "Plate", "Destination", "Last position", "Open the position on a map",
                "Status", "This link is no longer active", "Refreshes every 10 seconds",
                "Driver assigned", "Driver on the way", "Driver arrived", "Trip in progress", "Trip completed", "Trip cancelled"};
        StringBuilder names = new StringBuilder("[");
        for (int i = 0; i < t.length; i++) names.append(i == 0 ? "" : ",").append('"').append(t[i]).append('"');
        names.append(']');
        return "<!doctype html><html lang=\"" + (arabic ? "ar" : "en") + "\" dir=\"" + (arabic ? "rtl" : "ltr") + "\"><head>"
            + "<meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><meta name=\"robots\" content=\"noindex\">"
            + "<title>" + t[0] + "</title><style>"
            + "body{font-family:system-ui,sans-serif;margin:0;background:#100d24;color:#f1efff;display:flex;justify-content:center}"
            + "main{width:100%;max-width:420px;padding:24px}h1{font-size:22px;margin:0 0 16px}"
            + ".card{background:#1b1736;border-radius:20px;padding:20px}.row{display:flex;justify-content:space-between;gap:12px;padding:10px 0;border-bottom:1px solid #2f2a55}"
            + ".row:last-child{border:0}.k{opacity:.7}.status{font-size:20px;font-weight:600;margin-bottom:8px;color:#ffc531}"
            + "a{color:#9c8bff}.small{opacity:.6;font-size:13px;margin-top:14px;text-align:center}"
            + "</style></head><body><main><h1>" + t[0] + "</h1><div class=\"card\" id=\"card\"><div class=\"status\" id=\"status\">…</div>"
            + "<div id=\"rows\"></div><p class=\"small\" id=\"link\"></p></div><p class=\"small\">" + t[9] + "</p></main><script>"
            + "const T=" + names + ",S={DRIVER_ASSIGNED:10,DRIVER_EN_ROUTE:11,DRIVER_ARRIVED:12,IN_PROGRESS:13,COMPLETED:14,CANCELLED:15};"
            + "const q=id=>document.getElementById(id);"
            + "function row(k,v){if(!v)return;const r=document.createElement('div');r.className='row';const a=document.createElement('span');a.className='k';"
            + "a.textContent=k;const b=document.createElement('span');b.textContent=v;r.append(a,b);q('rows').append(r)}"
            + "async function load(){try{const x=await fetch('/api/public/trips/" + token + "',{cache:'no-store'});"
            + "if(!x.ok){q('status').textContent=T[8];q('rows').replaceChildren();return}"
            + "const d=await x.json();q('status').textContent=T[S[d.status]]||d.status;q('rows').replaceChildren();"
            + "row(T[1],d.driverFirstName);row(T[2],d.vehicle);row(T[3],d.plate);row(T[4],d.dropoffAddress);"
            + "const l=q('link');l.replaceChildren();if(d.lat!=null){const a=document.createElement('a');"
            + "a.href='https://www.openstreetmap.org/?mlat='+encodeURIComponent(d.lat)+'&mlon='+encodeURIComponent(d.lng)+'#map=16/'+encodeURIComponent(d.lat)+'/'+encodeURIComponent(d.lng);"
            + "a.textContent=T[6];a.rel='noopener noreferrer';l.append(a)}}catch(e){}}"
            + "load();setInterval(load,10000)</script></body></html>";
    }
}
