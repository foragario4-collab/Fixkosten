package at.agar.fixkosten;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Fragt den Stand der Pakete bei Post, DHL und UPS ab. Gesendet wird nur die Sendungsnummer. */
public final class Track {

    interface Done { void run(); }

    private static final int JOB = 7301;
    private static final String PREFS = "track";
    private static final long EVERY = 3 * 60 * 60 * 1000L;
    private static final ExecutorService POOL = Executors.newSingleThreadExecutor();
    private static final Object LOCK = new Object();
    static volatile boolean appVisible = false;
    private static String upsToken = "";
    private static long upsUntil = 0, dhlLast = 0;

    private Track() { }

    /** Fehler, den die Oberfläche in Worte fasst: nokey, auth, notfound, limit, net, parse. */
    private static final class Fail extends Exception {
        Fail(String code) { super(code); }
    }

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE); }

    private static JSONObject obj(String s) {
        try { return new JSONObject(s); } catch (Exception e) { return new JSONObject(); }
    }

    /** Liste der offenen Sendungen aus der Oberfläche: {n: Mitteilungen an, l: [{id, c, nr, t}]}. */
    static void setList(Context ctx, String json) {
        JSONObject in = obj(json);
        JSONArray l = in.optJSONArray("l");
        prefs(ctx).edit().putString("list", in.toString()).apply();
        JobScheduler js = (JobScheduler) ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null) return;
        if (l == null || l.length() == 0) { js.cancel(JOB); return; }
        if (js.getPendingJob(JOB) != null) return;
        js.schedule(new JobInfo.Builder(JOB, new ComponentName(ctx, Job.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(EVERY)
                .setPersisted(true)
                .build());
    }

    static String info(Context ctx) {
        JSONObject k = keys(ctx), o = new JSONObject();
        try {
            o.put("res", obj(prefs(ctx).getString("res", "{}")));
            o.put("dhl", !k.optString("dhl").isEmpty());
            o.put("ups", !k.optString("ups").isEmpty() && !k.optString("upsS").isEmpty());
        } catch (Exception ignored) { }
        return o.toString();
    }

    /* ---------- Schlüssel: nur auf diesem Gerät, nicht in Sicherungen ---------- */

    private static File keyFile(Context c) { return new File(c.getNoBackupFilesDir(), "track_keys.json"); }

    private static JSONObject keys(Context c) {
        synchronized (LOCK) {
            File f = keyFile(c);
            if (!f.exists()) return new JSONObject();
            try (InputStream in = new FileInputStream(f)) { return obj(readAll(in)); } catch (IOException e) { return new JSONObject(); }
        }
    }

    static boolean setKeys(Context c, String json) {
        JSONObject in = obj(json), k = keys(c);
        try {
            for (String n : new String[]{"dhl", "ups", "upsS"}) if (in.has(n)) k.put(n, in.optString(n).trim());
            synchronized (LOCK) {
                try (OutputStream out = new FileOutputStream(keyFile(c))) { out.write(k.toString().getBytes(StandardCharsets.UTF_8)); }
            }
            upsUntil = 0;
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /* ---------- Abfragen ---------- */

    /** maxAge: nur prüfen, was älter ist (Millisekunden). only: nur diese Bestellung, sonst leer. */
    static void check(Context c, long maxAge, String only, Done done) {
        final Context ctx = c.getApplicationContext();
        POOL.execute(() -> {
            try { runAll(ctx, maxAge, only == null ? "" : only); } catch (Exception ignored) { }
            if (done != null) done.run();
        });
    }

    private static void runAll(Context ctx, long maxAge, String only) throws Exception {
        JSONObject in = obj(prefs(ctx).getString("list", "{}"));
        JSONArray l = in.optJSONArray("l");
        if (l == null) l = new JSONArray();
        JSONObject res = obj(prefs(ctx).getString("res", "{}")), next = new JSONObject();
        for (int i = 0; i < l.length(); i++) {
            JSONObject it = l.optJSONObject(i);
            if (it == null) continue;
            String id = it.optString("id"), nr = it.optString("nr");
            JSONObject old = res.optJSONObject(id);
            if (old != null && !nr.equals(old.optString("nr"))) old = null;
            long now = System.currentTimeMillis();
            boolean forced = !only.isEmpty() && only.equals(id);
            boolean due = old == null || (!old.optString("s").equals("delivered") && now - old.optLong("at") >= maxAge);
            if (!(forced || (only.isEmpty() && due))) { if (old != null) next.put(id, old); continue; }
            JSONObject r;
            try {
                r = fetch(ctx, it.optString("c"), nr);
            } catch (Fail e) {
                r = old == null ? new JSONObject() : old;
                r.put("err", e.getMessage());
            } catch (IOException e) {
                r = old == null ? new JSONObject() : old;
                r.put("err", "net");
            } catch (Exception e) {
                r = old == null ? new JSONObject() : old;
                r.put("err", "parse");
            }
            r.put("nr", nr);
            r.put("at", System.currentTimeMillis());
            if (old != null && in.optBoolean("n") && !appVisible) tell(ctx, id, it.optString("t"), res.optJSONObject(id), r);
            next.put(id, r);
        }
        prefs(ctx).edit().putString("res", next.toString()).apply();
    }

    private static void tell(Context ctx, String id, String title, JSONObject before, JSONObject r) {
        String s = r.optString("s");
        if (r.has("err") || before == null || s.equals(before.optString("s"))) return;
        String x;
        switch (s) {
            case "out": x = "Ist heute in Zustellung" + (r.has("e2") ? ", " + r.optString("e2") + " Uhr" : ""); break;
            case "pickup": x = "Liegt zur Abholung bereit"; break;
            case "delivered": x = "Wurde zugestellt"; break;
            case "problem": x = r.optString("x", "Es gibt ein Problem mit der Zustellung"); break;
            default: return;
        }
        ReminderReceiver.show(ctx, ("track|" + id).hashCode(), title.isEmpty() ? "Dein Paket" : title, x);
    }

    private static JSONObject fetch(Context ctx, String carrier, String nr) throws Exception {
        switch (carrier) {
            case "post": return post(nr);
            case "dhl": return dhl(ctx, nr);
            case "ups": return ups(ctx, nr);
            default: throw new Fail("notfound");
        }
    }

    private static JSONObject post(String nr) throws Exception {
        String q = "query ShipmentPublic($id: String!) { einzelsendung(sendungsnummer: $id) { status "
                + "estimatedDelivery { startDate endDate startTime endTime } "
                + "sendungsEvents { trackingStateKey text timestamp eventPlaceName } } }";
        JSONObject body = new JSONObject().put("query", q).put("variables", new JSONObject().put("id", nr));
        Answer a = http("https://api.post.at/sendungen/sv/graphqlPublic", body.toString(), "Content-Type", "application/json");
        JSONObject o;
        try { o = new JSONObject(a.text); } catch (Exception e) { a.check(); throw new Fail("parse"); }
        JSONArray errs = o.optJSONArray("errors");
        if (errs != null && errs.length() > 0) {
            if (errs.toString().contains("INVALID_ARGUMENT_IDENTITY_CODE")) throw new Fail("notfound");
            a.check();
            throw new Fail("parse");
        }
        a.check();
        JSONObject d = o.optJSONObject("data"), ship = d == null ? null : d.optJSONObject("einzelsendung");
        if (ship == null) throw new Fail("notfound");
        return TrackParse.post(ship);
    }

    private static JSONObject dhl(Context ctx, String nr) throws Exception {
        String key = keys(ctx).optString("dhl");
        if (key.isEmpty()) throw new Fail("nokey");
        long wait = dhlLast + 5200 - System.currentTimeMillis(); // DHL erlaubt eine Abfrage alle 5 Sekunden
        if (wait > 0) Thread.sleep(wait);
        dhlLast = System.currentTimeMillis();
        Answer a = http("https://api-eu.dhl.com/track/shipments?language=de&trackingNumber=" + URLEncoder.encode(nr, "UTF-8"), null, "DHL-API-Key", key);
        a.check();
        return TrackParse.dhl(new JSONObject(a.text));
    }

    private static JSONObject ups(Context ctx, String nr) throws Exception {
        JSONObject k = keys(ctx);
        String id = k.optString("ups"), secret = k.optString("upsS");
        if (id.isEmpty() || secret.isEmpty()) throw new Fail("nokey");
        if (System.currentTimeMillis() > upsUntil) {
            String basic = Base64.encodeToString((id + ":" + secret).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
            Answer t = http("https://onlinetools.ups.com/security/v1/oauth/token", "grant_type=client_credentials",
                    "Content-Type", "application/x-www-form-urlencoded", "Authorization", "Basic " + basic);
            if (t.code == 400) throw new Fail("auth");
            t.check();
            JSONObject o = new JSONObject(t.text);
            upsToken = o.optString("access_token");
            upsUntil = System.currentTimeMillis() + Math.max(60, o.optLong("expires_in", 3600) - 120) * 1000;
        }
        Answer a = http("https://onlinetools.ups.com/api/track/v1/details/" + URLEncoder.encode(nr, "UTF-8") + "?locale=de_AT", null,
                "Authorization", "Bearer " + upsToken, "transId", UUID.randomUUID().toString().replace("-", ""), "transactionSrc", "organizer");
        if (a.code == 401) upsUntil = 0;
        if (a.code == 400) throw new Fail("notfound");
        a.check();
        JSONObject r = TrackParse.ups(new JSONObject(a.text));
        if (r == null) throw new Fail("notfound");
        return r;
    }

    private static final class Answer {
        int code;
        String text = "";

        void check() throws Fail {
            if (code == 404) throw new Fail("notfound");
            if (code == 401 || code == 403) throw new Fail("auth");
            if (code == 429) throw new Fail("limit");
            if (code < 200 || code > 299) throw new Fail("net");
        }
    }

    private static Answer http(String url, String body, String... head) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(15000);
            c.setReadTimeout(20000);
            c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty("Accept-Language", "de");
            for (int i = 0; i + 1 < head.length; i += 2) c.setRequestProperty(head[i], head[i + 1]);
            if (body != null) {
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                try (OutputStream o = c.getOutputStream()) { o.write(body.getBytes(StandardCharsets.UTF_8)); }
            }
            Answer a = new Answer();
            a.code = c.getResponseCode();
            InputStream in = a.code >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in != null) try (InputStream s = in) { a.text = readAll(s); }
            return a;
        } finally {
            c.disconnect();
        }
    }

    private static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0 && b.size() < 2_000_000) b.write(buf, 0, n);
        return new String(b.toByteArray(), StandardCharsets.UTF_8);
    }

    /** Prüft im Hintergrund alle paar Stunden. */
    public static final class Job extends JobService {
        @Override
        public boolean onStartJob(JobParameters p) {
            check(this, 60 * 60 * 1000L, "", () -> {
                MainActivity.trackChanged();
                jobFinished(p, false);
            });
            return true;
        }

        @Override
        public boolean onStopJob(JobParameters p) { return false; }
    }
}
