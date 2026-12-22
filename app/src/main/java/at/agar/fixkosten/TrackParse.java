package at.agar.fixkosten;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Macht aus den Antworten von Post, DHL und UPS ein gemeinsames Ergebnis:
 * s = Stand (pre, transit, out, pickup, delivered, problem, unknown), x = Text, p = Ort, t = Zeitpunkt,
 * e / e2 = voraussichtlicher Tag / Zeitfenster, d = Tag der Zustellung, ev = Verlauf (neueste zuerst).
 * Namen und Adressen aus den Antworten werden nicht gelesen.
 */
final class TrackParse {

    static final ZoneId VIENNA = ZoneId.of("Europe/Vienna");
    private static final int MAX = 15;

    private TrackParse() { }

    /* ---------- Österreichische Post ---------- */

    static JSONObject post(JSONObject ship) throws JSONException {
        List<JSONObject> ev = new ArrayList<>();
        JSONArray raw = ship.optJSONArray("sendungsEvents");
        if (raw != null) for (int i = 0; i < raw.length(); i++) {
            JSONObject e = raw.optJSONObject(i);
            if (e == null) continue;
            long t = millis(str(e, "timestamp"));
            if (t <= 0) continue;
            JSONObject o = event(t, str(e, "text"), str(e, "eventPlaceName"));
            o.put("k", postState(str(e, "trackingStateKey")));
            ev.add(o);
        }
        ev.sort((a, b) -> Long.compare(b.optLong("t"), a.optLong("t")));
        if (ev.isEmpty()) return result("pre", "Noch keine Daten bei der Post", "", 0, ev);

        String s = "unknown";
        for (JSONObject e : ev) if (!e.optString("k").isEmpty()) { s = e.optString("k"); break; }
        for (JSONObject e : ev) e.remove("k");
        JSONObject first = ev.get(0);
        JSONObject r = result(s, first.optString("x"), first.optString("p"), first.optLong("t"), ev);
        JSONObject eta = ship.optJSONObject("estimatedDelivery");
        if (eta != null && open(s)) {
            String day = str(eta, "startDate");
            if (day.length() >= 10) r.put("e", day.substring(0, 10));
            window(r, str(eta, "startTime"), str(eta, "endTime"));
        }
        return r;
    }

    private static String postState(String key) {
        String k = key.replace("_", "").toLowerCase(Locale.ROOT);
        if (k.isEmpty()) return "";
        if (k.startsWith("readyforpickup") || k.equals("notified")) return "pickup";
        switch (k) {
            case "pendinginformation": case "parcelstamp": case "aviso": case "allespost":
                return "pre";
            case "deliveryhandover": case "indistribution": case "customsclearance": case "deliveryincustoms":
                return "transit";
            case "indelivery":
                return "out";
            case "delivered": case "deliveryparked":
                return "delivered";
            case "deliveryinreturn": case "deliverydelayed": case "deliveryinterupted": case "deliveryinterrupted":
            case "notreachable": case "deliveryattemptfailed": case "returnedtosender":
                return "problem";
            default:
                return "unknown";
        }
    }

    /* ---------- DHL ---------- */

    static JSONObject dhl(JSONObject root) throws JSONException {
        JSONArray ships = root.optJSONArray("shipments");
        JSONObject ship = ships == null ? null : ships.optJSONObject(0);
        JSONObject cur = ship == null ? null : ship.optJSONObject("status");
        if (cur == null) throw new JSONException("keine Sendung");
        String text = dhlText(cur), low = text.toLowerCase(Locale.ROOT), s;
        switch (str(cur, "statusCode")) {
            case "pre-transit": s = "pre"; break;
            case "transit": s = "transit"; break;
            case "delivered": s = "delivered"; break;
            case "failure": s = "problem"; break;
            default: s = "unknown";
        }
        String code = str(cur, "status");
        if (code.equals("ZU")) s = "delivered";
        else if (code.equals("PO")) s = "out";
        else if (s.equals("transit")) {
            if (low.contains("zustellfahrzeug") || low.contains("in zustellung")) s = "out";
            else if (low.contains("zur abholung bereit") || low.contains("abholbereit")) s = "pickup";
        }
        List<JSONObject> ev = new ArrayList<>();
        JSONArray raw = ship.optJSONArray("events");
        if (raw != null) for (int i = 0; i < raw.length(); i++) {
            JSONObject e = raw.optJSONObject(i);
            if (e == null) continue;
            long t = millis(str(e, "timestamp"));
            if (t > 0) ev.add(event(t, dhlText(e), dhlPlace(e)));
        }
        ev.sort((a, b) -> Long.compare(b.optLong("t"), a.optLong("t")));
        JSONObject r = result(s, text, dhlPlace(cur), millis(str(cur, "timestamp")), ev);
        if (open(s)) {
            JSONObject f = ship.optJSONObject("estimatedDeliveryTimeFrame");
            String from = f == null ? "" : str(f, "estimatedFrom"), to = f == null ? "" : str(f, "estimatedThrough");
            String day = from.isEmpty() ? str(ship, "estimatedTimeOfDelivery") : from;
            if (day.length() >= 10) r.put("e", day.substring(0, 10));
            if (from.length() > 15 && to.length() > 15) window(r, from.substring(11, 16), to.substring(11, 16));
        }
        return r;
    }

    private static String dhlText(JSONObject o) {
        String d = str(o, "description");
        return d.isEmpty() ? str(o, "status") : d;
    }

    private static String dhlPlace(JSONObject o) {
        JSONObject l = o.optJSONObject("location"), a = l == null ? null : l.optJSONObject("address");
        String p = a == null ? "" : str(a, "addressLocality");
        p = p.replaceAll("(?i),?\\s*(deutschland|germany)$", "").trim();
        return p;
    }

    /* ---------- UPS ---------- */

    /** null = UPS kennt die Nummer noch nicht. */
    static JSONObject ups(JSONObject root) throws JSONException {
        JSONObject tr = root.optJSONObject("trackResponse");
        JSONArray ships = tr == null ? null : tr.optJSONArray("shipment");
        JSONObject ship = ships == null ? null : ships.optJSONObject(0);
        if (ship == null) throw new JSONException("keine Sendung");
        JSONArray packs = ship.optJSONArray("package");
        JSONObject pack = packs == null ? null : packs.optJSONObject(0);
        if (pack == null) return null;

        List<JSONObject> ev = new ArrayList<>();
        JSONObject latest = null;
        JSONArray act = pack.optJSONArray("activity");
        if (act != null) for (int i = 0; i < act.length(); i++) {
            JSONObject a = act.optJSONObject(i);
            JSONObject st = a == null ? null : a.optJSONObject("status");
            if (st == null) continue;
            if (latest == null) latest = st;
            JSONObject l = a.optJSONObject("location"), ad = l == null ? null : l.optJSONObject("address");
            long t = upsMillis(str(a, "date"), str(a, "time"));
            if (t > 0) ev.add(event(t, str(st, "description"), ad == null ? "" : str(ad, "city")));
        }
        JSONObject cur = pack.optJSONObject("currentStatus");
        if (cur == null || (str(cur, "type").isEmpty() && latest != null)) cur = latest;
        if (cur == null) return null;
        String s;
        switch (str(cur, "type")) {
            case "M": case "MV": s = "pre"; break;
            case "P": case "I": case "W": case "DO": case "DD": case "U": s = "transit"; break;
            case "O": s = "out"; break;
            case "D": s = "delivered"; break;
            case "X": case "RS": s = "problem"; break;
            default: s = "unknown";
        }
        String num = str(cur, "statusCode");
        // „D“ umfasst laut UPS auch „in Zustellung“: der genaue Code entscheidet.
        if (num.equals("021") || str(cur, "code").equals("OT")) s = "out";
        else if (s.equals("unknown") && num.equals("011")) s = "delivered";
        else if (s.equals("delivered") && !num.equals("011") && !hasDelivered(pack)) s = "out";
        JSONObject ap = pack.optJSONObject("accessPointInformation");
        if (!s.equals("delivered") && ap != null && !str(ap, "pickupByDate").isEmpty()) s = "pickup";

        String text = str(cur, "description");
        if (text.isEmpty() && latest != null) text = str(latest, "description");
        JSONObject r = result(s, text, ev.isEmpty() ? "" : ev.get(0).optString("p"), ev.isEmpty() ? 0 : ev.get(0).optLong("t"), ev);
        JSONArray days = pack.optJSONArray("deliveryDate");
        String del = "", eta = "";
        if (days != null) for (int i = 0; i < days.length(); i++) {
            JSONObject d = days.optJSONObject(i);
            if (d == null || str(d, "date").length() != 8) continue;
            String v = str(d, "date"), day = v.substring(0, 4) + "-" + v.substring(4, 6) + "-" + v.substring(6);
            if (str(d, "type").equals("DEL")) del = day;
            else if (eta.isEmpty() || str(d, "type").equals("RDD")) eta = day;
        }
        if (s.equals("delivered") && !del.isEmpty()) r.put("d", del);
        if (open(s) && !eta.isEmpty()) {
            r.put("e", eta);
            JSONObject w = pack.optJSONObject("deliveryTime");
            String a = w == null ? "" : str(w, "startTime"), b = w == null ? "" : str(w, "endTime");
            if (a.length() >= 4 && b.length() >= 4) {
                window(r, a.substring(0, 2) + ":" + a.substring(2, 4), b.substring(0, 2) + ":" + b.substring(2, 4));
            }
        }
        return r;
    }

    private static boolean hasDelivered(JSONObject pack) {
        JSONArray d = pack.optJSONArray("deliveryDate");
        if (d != null) for (int i = 0; i < d.length(); i++) {
            JSONObject o = d.optJSONObject(i);
            if (o != null && str(o, "type").equals("DEL")) return true;
        }
        return false;
    }

    private static long upsMillis(String d, String t) {
        if (d.length() != 8) return 0;
        String h = t.length() >= 4 ? t.substring(0, 2) + ":" + t.substring(2, 4) : "00:00";
        return millis(d.substring(0, 4) + "-" + d.substring(4, 6) + "-" + d.substring(6) + "T" + h + ":00");
    }

    /* ---------- Gemeinsames ---------- */

    private static boolean open(String s) { return !s.equals("delivered") && !s.equals("pickup"); }

    private static void window(JSONObject r, String a, String b) throws JSONException {
        if (a.length() >= 5 && b.length() >= 5) r.put("e2", a.substring(0, 5) + "–" + b.substring(0, 5));
    }

    private static JSONObject event(long t, String x, String p) throws JSONException {
        return new JSONObject().put("t", t).put("x", x).put("p", p);
    }

    private static JSONObject result(String s, String x, String p, long t, List<JSONObject> ev) throws JSONException {
        JSONObject r = new JSONObject().put("s", s).put("x", x).put("p", p).put("t", t);
        JSONArray a = new JSONArray();
        for (int i = 0; i < ev.size() && i < MAX; i++) a.put(ev.get(i));
        r.put("ev", a);
        if (s.equals("delivered") && t > 0) r.put("d", Instant.ofEpochMilli(t).atZone(VIENNA).toLocalDate().toString());
        return r;
    }

    /** Zeitangabe mit oder ohne Zeitzone; ohne Zone gilt die Ortszeit. 0 = nicht lesbar. */
    static long millis(String v) {
        if (v.isEmpty()) return 0;
        try { return OffsetDateTime.parse(v).toInstant().toEpochMilli(); } catch (Exception ignored) { }
        try { return LocalDateTime.parse(v).atZone(VIENNA).toInstant().toEpochMilli(); } catch (Exception ignored) { }
        try { return LocalDate.parse(v.substring(0, 10)).atStartOfDay(VIENNA).toInstant().toEpochMilli(); } catch (Exception ignored) { }
        return 0;
    }

    /** Text ohne null und ohne HTML-Reste. */
    static String str(JSONObject o, String k) {
        if (o.isNull(k)) return "";
        return o.optString(k, "").replaceAll("<[^>]*>", " ").replace("&nbsp;", " ").replace("&quot;", "\"")
                .replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&").replaceAll("\\s+", " ").trim();
    }
}
