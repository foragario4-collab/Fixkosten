package at.agar.fixkosten;

import android.app.DownloadManager;
import android.content.Context;
import android.database.Cursor;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.net.Uri;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.os.Bundle;

import com.google.ai.edge.litertlm.Backend;
import com.google.ai.edge.litertlm.Content;
import com.google.ai.edge.litertlm.Contents;
import com.google.ai.edge.litertlm.Conversation;
import com.google.ai.edge.litertlm.ConversationConfig;
import com.google.ai.edge.litertlm.Engine;
import com.google.ai.edge.litertlm.EngineConfig;
import com.google.ai.edge.litertlm.Message;
import com.google.ai.edge.litertlm.MessageCallback;
import com.google.ai.edge.litertlm.ThinkingConfig;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Offline-KI (Gemma über LiteRT-LM): Modell laden, Chat, Spracheingabe, Vorlesen.
 * Alles läuft auf dem Handy, nach dem einmaligen Download ohne Internet.
 */
final class AiAssistant {

    interface Js { void run(String code); }

    static final String[][] MODELS = {
            // id, Repo, Datei, ungefähre Größe in Bytes
            {"e2b", "litert-community/gemma-4-E2B-it-litert-lm", "gemma-4-E2B-it.litertlm", "2583000000"},
            {"e4b", "litert-community/gemma-4-E4B-it-litert-lm", "gemma-4-E4B-it.litertlm", "3654000000"},
    };

    private final Context ctx;
    private final Js js;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();

    private Engine engine;
    private Conversation conv;
    private String loadedId;
    private String backendName = "";
    private volatile boolean busy = false;

    private volatile boolean recording = false;
    private Thread recThread;
    private final ByteArrayOutputStream pcm = new ByteArrayOutputStream();
    private static final int RATE = 16000;

    private TextToSpeech tts;
    private volatile int ttsState = 0; // 0 = unbekannt, 1 = bereit, -1 = keine Sprachausgabe

    AiAssistant(Context ctx, Js js) {
        this.ctx = ctx.getApplicationContext();
        this.js = js;
    }

    /* ---------------- Modelle & Download ---------------- */

    private static String[] model(String id) {
        for (String[] m : MODELS) if (m[0].equals(id)) return m;
        return MODELS[0];
    }

    private File modelDir() {
        File d = ctx.getExternalFilesDir("models");
        if (d == null) d = new File(ctx.getFilesDir(), "models");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private File modelFile(String id) { return new File(modelDir(), model(id)[2]); }

    private long prefLong(String k) { return ctx.getSharedPreferences("ai", Context.MODE_PRIVATE).getLong(k, -1); }
    private void prefPut(String k, long v) { ctx.getSharedPreferences("ai", Context.MODE_PRIVATE).edit().putLong(k, v).apply(); }

    String info() {
        try {
            JSONObject o = new JSONObject();
            JSONArray arr = new JSONArray();
            for (String[] m : MODELS) {
                JSONObject x = new JSONObject();
                File f = modelFile(m[0]);
                long dl = prefLong("dl_" + m[0]);
                boolean downloading = dl >= 0;
                x.put("id", m[0]);
                x.put("size", Long.parseLong(m[3]));
                x.put("ready", f.exists() && !downloading && f.length() > 100_000_000L);
                x.put("bytes", f.exists() ? f.length() : 0);
                x.put("downloading", downloading);
                arr.put(x);
            }
            o.put("models", arr);
            o.put("loaded", loadedId == null ? JSONObject.NULL : loadedId);
            o.put("backend", backendName);
            o.put("busy", busy);
            o.put("free", modelDir().getUsableSpace());
            o.put("tts", ttsState);
            return o.toString();
        } catch (Exception e) {
            return "{}";
        }
    }

    void download(String id) {
        String[] m = model(id);
        if (prefLong("dl_" + id) >= 0) return;
        File f = modelFile(id);
        if (f.exists()) f.delete();
        DownloadManager dm = (DownloadManager) ctx.getSystemService(Context.DOWNLOAD_SERVICE);
        if (dm == null) {
            js.run("window.onAiDlDone&&onAiDlDone('" + id + "',false,'Download nicht möglich')");
            return;
        }
        Uri uri = Uri.parse("https://huggingface.co/" + m[1] + "/resolve/main/" + m[2] + "?download=true");
        DownloadManager.Request r = new DownloadManager.Request(uri);
        r.setTitle("KI-Modell für Organizer");
        r.setDescription(m[2]);
        r.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE);
        r.setAllowedOverMetered(true);
        r.setAllowedOverRoaming(false);
        r.setDestinationInExternalFilesDir(ctx, "models", m[2]);
        long dlId = dm.enqueue(r);
        prefPut("dl_" + id, dlId);
    }

    /** Fortschritt des laufenden Downloads als JSON: {state, bytes, total}. */
    String downloadState(String id) {
        long dlId = prefLong("dl_" + id);
        try {
            JSONObject o = new JSONObject();
            if (dlId < 0) {
                File f = modelFile(id);
                o.put("state", f.exists() && f.length() > 100_000_000L ? "done" : "none");
                o.put("bytes", f.exists() ? f.length() : 0);
                o.put("total", Long.parseLong(model(id)[3]));
                return o.toString();
            }
            DownloadManager dm = (DownloadManager) ctx.getSystemService(Context.DOWNLOAD_SERVICE);
            Cursor c = dm.query(new DownloadManager.Query().setFilterById(dlId));
            String state = "none";
            long bytes = 0, total = Long.parseLong(model(id)[3]);
            String reason = "";
            if (c != null) {
                try {
                    if (c.moveToFirst()) {
                        int st = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
                        bytes = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR));
                        long t = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES));
                        if (t > 0) total = t;
                        if (st == DownloadManager.STATUS_SUCCESSFUL) state = "done";
                        else if (st == DownloadManager.STATUS_FAILED) {
                            state = "failed";
                            reason = String.valueOf(c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)));
                        } else if (st == DownloadManager.STATUS_PAUSED) state = "paused";
                        else state = "running";
                    }
                } finally {
                    c.close();
                }
            }
            if (state.equals("done") || state.equals("failed") || state.equals("none")) {
                prefPut("dl_" + id, -1);
                if (!state.equals("done")) {
                    File f = modelFile(id);
                    if (f.exists()) f.delete();
                }
            }
            o.put("state", state);
            o.put("bytes", bytes);
            o.put("total", total);
            o.put("reason", reason);
            return o.toString();
        } catch (Exception e) {
            return "{\"state\":\"none\",\"bytes\":0,\"total\":0}";
        }
    }

    void cancelDownload(String id) {
        long dlId = prefLong("dl_" + id);
        if (dlId >= 0) {
            DownloadManager dm = (DownloadManager) ctx.getSystemService(Context.DOWNLOAD_SERVICE);
            if (dm != null) dm.remove(dlId);
            prefPut("dl_" + id, -1);
        }
        File f = modelFile(id);
        if (f.exists()) f.delete();
    }

    void delete(final String id) {
        worker.execute(() -> {
            if (id.equals(loadedId)) unloadNow();
            cancelDownload(id);
            js.run("window.onAiInfo&&onAiInfo()");
        });
    }

    /* ---------------- Laden & Chat ---------------- */

    private void unloadNow() {
        try { if (conv != null) conv.close(); } catch (Exception ignored) { }
        try { if (engine != null) engine.close(); } catch (Exception ignored) { }
        conv = null;
        engine = null;
        loadedId = null;
        backendName = "";
    }

    void unload() { worker.execute(this::unloadNow); }

    /** Lädt das Modell (ca. 5–15 Sekunden). pref: "auto", "gpu" oder "cpu". */
    void load(final String id, final String pref) {
        worker.execute(() -> {
            if (id.equals(loadedId) && engine != null) {
                js.run("window.onAiLoaded&&onAiLoaded(true," + JSONObject.quote(backendName) + ",'')");
                return;
            }
            unloadNow();
            File f = modelFile(id);
            if (!f.exists()) {
                js.run("window.onAiLoaded&&onAiLoaded(false,'','Modell ist noch nicht heruntergeladen')");
                return;
            }
            busy = true;
            String err = "";
            boolean ok = false;
            String[] order = "cpu".equals(pref) ? new String[]{"cpu"} : "gpu".equals(pref) ? new String[]{"gpu"} : new String[]{"gpu", "cpu"};
            for (String b : order) {
                try {
                    Backend backend = b.equals("gpu") ? new Backend.GPU() : new Backend.CPU(null, null);
                    EngineConfig cfg = new EngineConfig(f.getAbsolutePath(), backend, null,
                            new Backend.CPU(null, null), 4096, null, ctx.getCacheDir().getAbsolutePath());
                    Engine e = new Engine(cfg);
                    e.initialize();
                    engine = e;
                    loadedId = id;
                    backendName = b.equals("gpu") ? "GPU" : "CPU";
                    ok = true;
                    break;
                } catch (Throwable t) {
                    err = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
                    try { if (engine != null) engine.close(); } catch (Exception ignored) { }
                    engine = null;
                }
            }
            busy = false;
            js.run("window.onAiLoaded&&onAiLoaded(" + ok + "," + JSONObject.quote(backendName) + "," + JSONObject.quote(ok ? "" : err) + ")");
        });
    }

    /** Neues Gespräch mit aktuellem Wissen (Termine, Zahlungen …) als Systemanweisung. */
    void newChat(final String system) {
        worker.execute(() -> {
            try { if (conv != null) conv.close(); } catch (Exception ignored) { }
            conv = null;
            if (engine == null) return;
            try {
                ConversationConfig cc = new ConversationConfig(
                        Contents.Companion.of(system == null ? "" : system),
                        new ArrayList<Message>(), new ArrayList<>(), null, true, null,
                        new HashMap<String, Object>(), null, false, 768, new ThinkingConfig(false, 0));
                conv = engine.createConversation(cc);
            } catch (Throwable t) {
                js.run("window.onAiError&&onAiError(" + JSONObject.quote(msg(t)) + ")");
            }
        });
    }

    private static String msg(Throwable t) {
        return t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
    }

    private void stream(final Contents contents) {
        worker.execute(() -> {
            if (engine == null || conv == null) {
                js.run("window.onAiError&&onAiError('Die KI ist noch nicht bereit')");
                return;
            }
            busy = true;
            final Object done = new Object();
            final boolean[] finished = {false};
            try {
                conv.sendMessageStream(contents, new MessageCallback() {
                    @Override
                    public void onMessage(Message message) {
                        String s = message.toString();
                        if (s != null && !s.isEmpty()) js.run("window.onAiChunk&&onAiChunk(" + JSONObject.quote(s) + ")");
                    }

                    @Override
                    public void onDone() {
                        js.run("window.onAiDone&&onAiDone()");
                        synchronized (done) { finished[0] = true; done.notifyAll(); }
                    }

                    @Override
                    public void onError(Throwable throwable) {
                        js.run("window.onAiError&&onAiError(" + JSONObject.quote(msg(throwable)) + ")");
                        synchronized (done) { finished[0] = true; done.notifyAll(); }
                    }
                });
                // Auf das Ende warten, damit Aufträge nacheinander laufen
                synchronized (done) {
                    long until = System.currentTimeMillis() + 180_000L;
                    while (!finished[0] && System.currentTimeMillis() < until) done.wait(500);
                }
            } catch (Throwable t) {
                js.run("window.onAiError&&onAiError(" + JSONObject.quote(msg(t)) + ")");
            } finally {
                busy = false;
            }
        });
    }

    void send(String text) {
        stream(Contents.Companion.of(text == null ? "" : text));
    }

    void stop() {
        try { if (conv != null) conv.cancelProcess(); } catch (Throwable ignored) { }
    }

    /* ---------------- Spracheingabe ---------------- */

    boolean recStart() {
        if (recording) return true;
        final int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        final AudioRecord ar;
        try {
            ar = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, RATE));
            if (ar.getState() != AudioRecord.STATE_INITIALIZED) { ar.release(); return false; }
        } catch (SecurityException e) {
            return false;
        } catch (Exception e) {
            return false;
        }
        synchronized (pcm) { pcm.reset(); }
        recording = true;
        recThread = new Thread(() -> {
            byte[] buf = new byte[Math.max(min, 3200)];
            try {
                ar.startRecording();
                long last = 0;
                while (recording) {
                    int n = ar.read(buf, 0, buf.length);
                    if (n > 0) {
                        synchronized (pcm) {
                            pcm.write(buf, 0, n);
                            if (pcm.size() > RATE * 2 * 60) { recording = false; } // höchstens 60 s
                        }
                        long now = System.currentTimeMillis();
                        if (now - last > 120) {
                            last = now;
                            double sum = 0;
                            for (int i = 0; i + 1 < n; i += 2) {
                                short v = (short) ((buf[i] & 0xff) | (buf[i + 1] << 8));
                                sum += (double) v * v;
                            }
                            double rms = Math.sqrt(sum / Math.max(1, n / 2)) / 32768.0;
                            // Lautstärke in Dezibel: -60 dB (Stille) bis -10 dB (laut) -> 0 bis 1
                            double db = 20 * Math.log10(Math.max(rms, 1e-6));
                            double lvl = Math.max(0, Math.min(1, (db + 60) / 50.0));
                            js.run("window.onAiLevel&&onAiLevel(" + String.format(Locale.US, "%.3f", lvl) + ")");
                        }
                    }
                }
            } catch (Exception ignored) {
            } finally {
                try { ar.stop(); } catch (Exception ignored) { }
                ar.release();
            }
        });
        recThread.start();
        return true;
    }

    /** Aufnahme beenden; send=true schickt sie an die KI. */
    void recStop(boolean send, final String instruction) {
        recording = false;
        try { if (recThread != null) recThread.join(1500); } catch (InterruptedException ignored) { }
        recThread = null;
        byte[] data;
        synchronized (pcm) { data = pcm.toByteArray(); pcm.reset(); }
        if (!send) return;
        if (data.length < RATE / 2) { // unter 0,25 s
            js.run("window.onAiError&&onAiError('Die Aufnahme war zu kurz')");
            return;
        }
        byte[] wav = wav(data);
        List<Content> parts = new ArrayList<>();
        parts.add(new Content.AudioBytes(wav));
        parts.add(new Content.Text(instruction == null ? "" : instruction));
        stream(Contents.Companion.of(parts));
    }

    private static byte[] wav(byte[] pcmData) {
        int dataLen = pcmData.length, byteRate = RATE * 2;
        byte[] h = new byte[44];
        put(h, 0, "RIFF"); le32(h, 4, 36 + dataLen); put(h, 8, "WAVE"); put(h, 12, "fmt ");
        le32(h, 16, 16); le16(h, 20, 1); le16(h, 22, 1); le32(h, 24, RATE); le32(h, 28, byteRate);
        le16(h, 32, 2); le16(h, 34, 16); put(h, 36, "data"); le32(h, 40, dataLen);
        byte[] out = new byte[44 + dataLen];
        System.arraycopy(h, 0, out, 0, 44);
        System.arraycopy(pcmData, 0, out, 44, dataLen);
        return out;
    }

    private static void put(byte[] b, int o, String s) { for (int i = 0; i < 4; i++) b[o + i] = (byte) s.charAt(i); }
    private static void le32(byte[] b, int o, int v) { b[o] = (byte) v; b[o + 1] = (byte) (v >> 8); b[o + 2] = (byte) (v >> 16); b[o + 3] = (byte) (v >> 24); }
    private static void le16(byte[] b, int o, int v) { b[o] = (byte) v; b[o + 1] = (byte) (v >> 8); }

    /* ---------------- Internet-Suche (OpenStreetMap, ohne Konto) ---------------- */

    private static String get(String u, int maxBytes, String accept) throws Exception {
        String cur = u;
        for (int hop = 0; hop < 4; hop++) {
            HttpURLConnection c = (HttpURLConnection) new URL(cur).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(10000);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent", "Organizer-App/1.0 (privat, Android)");
            c.setRequestProperty("Accept", accept);
            c.setRequestProperty("Accept-Language", "de-AT,de;q=0.9");
            int code = c.getResponseCode();
            if (code >= 300 && code < 400) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null) break;
                cur = new URL(new URL(cur), loc).toString();
                continue;
            }
            if (code < 200 || code >= 300) { c.disconnect(); throw new Exception("HTTP " + code); }
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
                char[] buf = new char[8192];
                int n;
                while ((n = br.read(buf)) > 0 && sb.length() < maxBytes) sb.append(buf, 0, n);
            } finally {
                c.disconnect();
            }
            return sb.toString();
        }
        throw new Exception("Zu viele Weiterleitungen");
    }

    private static final Pattern TEL = Pattern.compile("href=[\"']tel:([^\"']{6,30})[\"']", Pattern.CASE_INSENSITIVE);

    /** Sucht Firmen/Orte und liefert Name, Adresse, Telefon, Öffnungszeiten, Webseite. */
    void webSearch(final String what, final String place) {
        new Thread(() -> {
            JSONObject out = new JSONObject();
            try {
                String q = (what == null ? "" : what.trim()) + (place == null || place.trim().isEmpty() ? "" : " " + place.trim());
                String url = "https://nominatim.openstreetmap.org/search?format=jsonv2&extratags=1&addressdetails=1&namedetails=1&limit=6&accept-language=de&q="
                        + URLEncoder.encode(q, "UTF-8");
                JSONArray res = new JSONArray(get(url, 400_000, "application/json"));
                JSONArray list = new JSONArray();
                for (int i = 0; i < res.length() && list.length() < 4; i++) {
                    JSONObject r = res.getJSONObject(i);
                    JSONObject ex = r.optJSONObject("extratags");
                    if (ex == null) ex = new JSONObject();
                    JSONObject ad = r.optJSONObject("address");
                    if (ad == null) ad = new JSONObject();
                    JSONObject o = new JSONObject();
                    String name = r.optString("name", "");
                    if (name.isEmpty()) name = r.optString("display_name", "").split(",")[0];
                    o.put("name", name);
                    String street = ad.optString("road", "") + (ad.has("house_number") ? " " + ad.optString("house_number") : "");
                    String city = ad.optString("postcode", "") + " " + ad.optString("city", ad.optString("town", ad.optString("village", "")));
                    o.put("adresse", (street.trim() + ", " + city.trim()).replaceAll("^, |, $", "").trim());
                    String phone = ex.optString("phone", ex.optString("contact:phone", ""));
                    String web = ex.optString("website", ex.optString("contact:website", ""));
                    o.put("oeffnungszeiten", ex.optString("opening_hours", ""));
                    o.put("webseite", web);
                    if (phone.isEmpty() && !web.isEmpty() && list.length() < 2) {
                        try {
                            Matcher m = TEL.matcher(get(web.startsWith("http") ? web : "https://" + web, 600_000, "text/html"));
                            if (m.find()) phone = java.net.URLDecoder.decode(m.group(1), "UTF-8").trim();
                            if (!phone.isEmpty()) o.put("telefon_quelle", "Webseite");
                        } catch (Exception ignored) { }
                    }
                    o.put("telefon", phone.split(";")[0].trim());
                    list.put(o);
                }
                out.put("ok", true);
                out.put("ergebnisse", list);
            } catch (Exception e) {
                try {
                    out.put("ok", false);
                    out.put("fehler", e instanceof java.net.UnknownHostException ? "Keine Internetverbindung" : msg(e));
                } catch (Exception ignored) { }
            }
            js.run("window.onWebResult&&onWebResult(" + JSONObject.quote(out.toString()) + ")");
        }).start();
    }

    /* ---------------- Vorlesen ---------------- */

    void ttsInit() {
        if (tts != null) return;
        try {
            tts = new TextToSpeech(ctx, status -> {
                if (status == TextToSpeech.SUCCESS) {
                    int r = tts.setLanguage(Locale.GERMAN);
                    ttsState = (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) ? -1 : 1;
                    tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                        @Override public void onStart(String id) { js.run("window.onAiSpeakStart&&onAiSpeakStart()"); }
                        @Override public void onDone(String id) { js.run("window.onAiSpeakDone&&onAiSpeakDone()"); }
                        @Override public void onError(String id) { js.run("window.onAiSpeakDone&&onAiSpeakDone()"); }
                        @Override public void onStop(String id, boolean interrupted) { js.run("window.onAiSpeakDone&&onAiSpeakDone(true)"); }
                    });
                } else {
                    ttsState = -1;
                }
                js.run("window.onAiInfo&&onAiInfo()");
            });
        } catch (Exception e) {
            ttsState = -1;
        }
    }

    void speak(String text) {
        if (tts == null) { ttsInit(); return; }
        if (ttsState != 1) { js.run("window.onAiSpeakDone&&onAiSpeakDone()"); return; }
        Bundle b = new Bundle();
        b.putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, "ai");
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, b, "ai");
    }

    void stopSpeak() {
        if (tts != null) tts.stop();
    }

    void shutdown() {
        recording = false;
        if (tts != null) { tts.shutdown(); tts = null; }
        worker.execute(this::unloadNow);
        worker.shutdown();
    }
}
