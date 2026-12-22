package at.agar.fixkosten;

import android.app.Activity;
import android.app.DownloadManager;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

public class MainActivity extends Activity {

    private WebView web;
    private FrameLayout root;
    private float density = 1f;
    private int navBottomPx = 0;
    private boolean pageReady = false;
    private static MainActivity instance;
    private volatile boolean downloading = false;
    private static final int REQ_NOTIF = 5150;
    private static final int REQ_FOLDER = 5161;
    private static final int REQ_SAVE = 5162;
    private static final int REQ_OPEN = 5163;
    private AppLock lock;
    private int curBg;
    private boolean curDark;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        density = getResources().getDisplayMetrics().density;
        instance = this;

        root = new FrameLayout(this);
        root.setBackgroundColor(bgColor());
        web = new WebView(this);
        web.setBackgroundColor(bgColor());
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        root.addView(web, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        setContentView(root);
        curDark = isDark();
        curBg = bgColor();
        lock = new AppLock(this, root);
        lock.onCreate(curBg, curDark);

        setupEdgeToEdge();

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        s.setTextZoom(100);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);

        removeOldAi();
        web.addJavascriptInterface(new Bridge(), "Android");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri u = request.getUrl();
                if ("file".equals(u.getScheme())) return false;
                openExternal(u.toString());
                return true;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                pageReady = true;
                pushInsetsToJs();
                pushDarkToJs();
            }
        });
        web.loadUrl("file:///android_asset/index.html");
    }

    /** Räumt das früher heruntergeladene KI-Modell (mehrere GB) samt laufendem Download einmalig weg. */
    private void removeOldAi() {
        final SharedPreferences done = getSharedPreferences("cleanup", MODE_PRIVATE);
        if (done.getBoolean("ai_removed", false)) return;
        final Context app = getApplicationContext();
        new Thread(() -> {
            try {
                SharedPreferences old = app.getSharedPreferences("ai", MODE_PRIVATE);
                DownloadManager dm = (DownloadManager) app.getSystemService(Context.DOWNLOAD_SERVICE);
                for (String k : new String[]{"dl_e2b", "dl_e4b"}) {
                    long id = old.getLong(k, -1);
                    if (id >= 0 && dm != null) dm.remove(id);
                }
                old.edit().clear().apply();
                boolean ok = deleteModels(app.getExternalFilesDir("models"));
                ok &= deleteModels(new File(app.getFilesDir(), "models"));
                File[] cache = app.getCacheDir().listFiles();
                if (cache != null) for (File f : cache) {
                    if (f.isFile() && f.getName().contains("litertlm")) f.delete();
                }
                if (ok) done.edit().putBoolean("ai_removed", true).apply();
            } catch (Exception ignored) {
                // beim nächsten Start wird es noch einmal versucht
            }
        }).start();
    }

    private static boolean deleteModels(File dir) {
        if (dir == null || !dir.exists()) return true;
        File[] files = dir.listFiles();
        if (files != null) for (File f : files) f.delete();
        return dir.delete();
    }

    /* ---------- Darstellung ---------- */

    private boolean isDark() {
        int mode = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return mode == Configuration.UI_MODE_NIGHT_YES;
    }

    private int bgColor() {
        return isDark() ? Color.BLACK : Color.rgb(0xF2, 0xF2, 0xF7);
    }

    @SuppressWarnings("deprecation")
    private void setupEdgeToEdge() {
        Window w = getWindow();
        w.setStatusBarColor(Color.TRANSPARENT);
        w.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 29) {
            w.setStatusBarContrastEnforced(false);
            w.setNavigationBarContrastEnforced(false);
        }
        if (Build.VERSION.SDK_INT >= 30) {
            w.setDecorFitsSystemWindows(false);
        } else {
            root.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
        applyBarAppearance();

        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int top, bottom, left, right, ime;
            if (Build.VERSION.SDK_INT >= 30) {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                Insets im = insets.getInsets(WindowInsets.Type.ime());
                top = bars.top; bottom = bars.bottom; left = bars.left; right = bars.right; ime = im.bottom;
            } else {
                top = insets.getSystemWindowInsetTop();
                bottom = insets.getSystemWindowInsetBottom();
                left = insets.getSystemWindowInsetLeft();
                right = insets.getSystemWindowInsetRight();
                ime = bottom > (int) (100 * density) ? bottom : 0;
                if (ime > 0) bottom = 0;
            }
            if (ime > 0) {
                root.setPadding(left, top, right, ime);
                navBottomPx = 0;
            } else {
                // Unten zeichnet die Seite selbst hinter die Gestenleiste (Apple-Look)
                root.setPadding(left, top, right, 0);
                navBottomPx = bottom;
            }
            pushInsetsToJs();
            if (Build.VERSION.SDK_INT >= 30) return WindowInsets.CONSUMED;
            return insets.consumeSystemWindowInsets();
        });
    }

    @SuppressWarnings("deprecation")
    private void applyBarAppearance() {
        boolean dark = isDark();
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                c.setSystemBarsAppearance(dark ? 0 : mask, mask);
            }
        } else {
            int flags = root.getSystemUiVisibility();
            int light = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            flags = dark ? (flags & ~light) : (flags | light);
            root.setSystemUiVisibility(flags);
        }
    }

    /** Wird von der Seite aufgerufen, wenn in der App Hell/Dunkel fest eingestellt ist. */
    @SuppressWarnings("deprecation")
    private void setBars(boolean dark) {
        int bg = dark ? Color.BLACK : Color.rgb(0xF2, 0xF2, 0xF7);
        curBg = bg;
        curDark = dark;
        root.setBackgroundColor(bg);
        web.setBackgroundColor(bg);
        getWindow().getDecorView().setBackgroundColor(bg);
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                c.setSystemBarsAppearance(dark ? 0 : mask, mask);
            }
        } else {
            int flags = root.getSystemUiVisibility();
            int light = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            flags = dark ? (flags & ~light) : (flags | light);
            root.setSystemUiVisibility(flags);
        }
    }

    private void pushInsetsToJs() {
        if (!pageReady || web == null) return;
        float cssPx = navBottomPx / density;
        web.evaluateJavascript("document.documentElement.style.setProperty('--nb','" + cssPx + "px')", null);
    }

    private void pushDarkToJs() {
        if (!pageReady || web == null) return;
        web.evaluateJavascript("window.setDark&&window.setDark(" + isDark() + ")", null);
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        root.setBackgroundColor(bgColor());
        web.setBackgroundColor(bgColor());
        getWindow().getDecorView().setBackgroundColor(bgColor());
        applyBarAppearance();
        pushDarkToJs();
        root.requestApplyInsets();
    }

    @Override
    protected void onStart() {
        super.onStart();
        lock.onStart(curBg, curDark);
        Track.appVisible = true;
    }

    @Override
    protected void onStop() {
        super.onStop();
        Track.appVisible = false;
        lock.onStop();
        final Context app = getApplicationContext();
        new Thread(() -> { if (Backup.folder(app) != null) Backup.run(app, readData(), false); }).start();
    }

    @Override
    protected void onResume() {
        super.onResume();
        lock.onResume();
        if (pageReady && web != null) web.evaluateJavascript("window.onResume&&window.onResume()", null);
    }

    @Override
    protected void onDestroy() {
        if (instance == this) instance = null;
        super.onDestroy();
    }

    /** Neue Paketdaten: die offene Oberfläche zeigt sie gleich an. */
    static void trackChanged() {
        MainActivity a = instance;
        if (a != null) a.js("window.onTrack&&window.onTrack()");
    }

    private void js(final String code) {
        runOnUiThread(() -> { if (web != null && pageReady) web.evaluateJavascript(code, null); });
    }

    /* ---------- Mitteilungen ---------- */

    private String notifState() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && nm.areNotificationsEnabled()) return "granted";
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) return "ask";
        return "denied";
    }

    private void requestNotif() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIF);
        } else {
            js("window.onNotifPerm&&window.onNotifPerm(" + "granted".equals(notifState()) + ")");
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_NOTIF) {
            boolean ok = grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            js("window.onNotifPerm&&window.onNotifPerm(" + ok + ")");
        }
    }

    private void showNotifSettings() {
        try {
            Intent i = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
            i.putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
            startActivity(i);
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
            } catch (Exception ignored) {
                Toast.makeText(this, "Einstellungen konnten nicht geöffnet werden", Toast.LENGTH_SHORT).show();
            }
        }
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        if (lock.locked()) { moveTaskToBack(true); return; }
        if (web == null || !pageReady) { super.onBackPressed(); return; }
        web.evaluateJavascript("(window.appBack&&window.appBack())?'1':'0'", value -> {
            if (value == null || !value.contains("1")) finish();
        });
    }

    /** Navigation zur Adresse: zuerst direkt starten, sonst Karten-App, sonst Karte im Browser. */
    private void openNavigation(String url) {
        int q = url.indexOf("q=");
        String addr = q < 0 ? "" : url.substring(q + 2);
        if (addr.isEmpty()) return;
        String[] tries = { "google.navigation:q=" + addr, "geo:0,0?q=" + addr };
        for (String u : tries) {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(u)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return;
            } catch (Exception ignored) { }
        }
        openExternal("https://www.google.com/maps/dir/?api=1&destination=" + addr);
    }

    private void openExternal(String url) {
        if (url.startsWith("geo:")) { openNavigation(url); return; }
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "Kein Browser gefunden", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this, "Link konnte nicht geöffnet werden", Toast.LENGTH_SHORT).show();
        }
    }

    /* ---------- In-App-Update ---------- */

    static void notifyUpdateFailed() {
        MainActivity a = instance;
        if (a != null) {
            a.downloading = false;
            a.js("window.onUpdateError&&window.onUpdateError('Installation abgebrochen')");
        }
    }

    private static String httpGet(String u) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(8000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("Accept", "application/json");
        c.setRequestProperty("User-Agent", "Fixkosten/1.0");
        try {
            int code = c.getResponseCode();
            if (code < 200 || code >= 300) throw new Exception("HTTP " + code);
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
            }
            return sb.toString();
        } finally {
            c.disconnect();
        }
    }

    private void checkUpdate(final boolean manual) {
        new Thread(() -> {
            try {
                JSONObject j = new JSONObject(httpGet("https://api.github.com/repos/" + BuildConfig.UPDATE_REPO + "/releases/latest"));
                String tag = j.optString("tag_name", "");
                int latest = 0;
                String digits = tag.replaceAll("[^0-9]", "");
                if (!digits.isEmpty() && digits.length() < 9) latest = Integer.parseInt(digits);
                String apk = "";
                JSONArray assets = j.optJSONArray("assets");
                if (assets != null) {
                    for (int i = 0; i < assets.length(); i++) {
                        JSONObject as = assets.getJSONObject(i);
                        if (as.optString("name", "").toLowerCase().endsWith(".apk")) {
                            apk = as.optString("browser_download_url", "");
                            break;
                        }
                    }
                }
                String notes = j.optString("body", "");
                if ("null".equals(notes)) notes = "";
                js("window.onUpdateInfo&&window.onUpdateInfo(" + latest + "," + JSONObject.quote(apk) + ","
                        + JSONObject.quote(notes) + "," + BuildConfig.VERSION_CODE + "," + manual + ")");
            } catch (Exception e) {
                js("window.onUpdateInfo&&window.onUpdateInfo(-1,'',''," + BuildConfig.VERSION_CODE + "," + manual + ")");
            }
        }).start();
    }

    private void installUpdate(final String url) {
        if (downloading) return;
        if (!getPackageManager().canRequestPackageInstalls()) {
            js("window.onUpdateNeedsPermission&&window.onUpdateNeedsPermission()");
            runOnUiThread(() -> {
                try {
                    Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName()));
                    startActivity(i);
                } catch (Exception e) {
                    Toast.makeText(this, "Bitte in den Einstellungen 'Unbekannte Apps installieren' erlauben", Toast.LENGTH_LONG).show();
                }
            });
            return;
        }
        downloading = true;
        new Thread(() -> {
            File apk = new File(getCacheDir(), "update.apk");
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(15000);
                c.setReadTimeout(30000);
                c.setInstanceFollowRedirects(true);
                c.setRequestProperty("User-Agent", "Fixkosten/1.0");
                c.setRequestProperty("Accept", "application/octet-stream");
                int code = c.getResponseCode();
                if (code < 200 || code >= 300) throw new Exception("HTTP " + code);
                long total = c.getContentLength();
                long done = 0;
                int lastPct = -1;
                try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(apk)) {
                    byte[] buf = new byte[32768];
                    int r;
                    while ((r = in.read(buf)) > 0) {
                        out.write(buf, 0, r);
                        done += r;
                        if (total > 0) {
                            int pct = (int) (done * 100 / total);
                            if (pct != lastPct && pct % 2 == 0) {
                                lastPct = pct;
                                js("window.onUpdateProgress&&window.onUpdateProgress(" + pct + ")");
                            }
                        }
                    }
                }
                js("window.onUpdateProgress&&window.onUpdateProgress(100)");
                installApk(apk);
            } catch (Exception e) {
                downloading = false;
                js("window.onUpdateError&&window.onUpdateError(" + JSONObject.quote("Download fehlgeschlagen") + ")");
            } finally {
                if (c != null) c.disconnect();
            }
        }).start();
    }

    private void installApk(File apk) throws Exception {
        PackageInstaller pi = getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(getPackageName());
        if (Build.VERSION.SDK_INT >= 31) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        }
        int sessionId = pi.createSession(params);
        PackageInstaller.Session session = pi.openSession(sessionId);
        try {
            try (OutputStream out = session.openWrite("base.apk", 0, apk.length());
                 InputStream in = new FileInputStream(apk)) {
                byte[] buf = new byte[65536];
                int r;
                while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
                session.fsync(out);
            }
            Intent intent = new Intent(this, UpdateReceiver.class);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE;
            PendingIntent pending = PendingIntent.getBroadcast(this, sessionId, intent, flags);
            session.commit(pending.getIntentSender());
            js("window.onUpdateInstalling&&window.onUpdateInstalling()");
        } catch (Exception e) {
            try { session.abandon(); } catch (Exception ignored) { }
            throw e;
        } finally {
            session.close();
            downloading = false;
        }
    }

    /* ---------- Speicher ---------- */

    private File dataFile() { return new File(getFilesDir(), "data.json"); }

    private synchronized String readData() {
        File f = dataFile();
        if (!f.exists()) return "";
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[(int) f.length()];
            int off = 0;
            while (off < buf.length) {
                int r = in.read(buf, off, buf.length - off);
                if (r < 0) break;
                off += r;
            }
            return new String(buf, 0, off, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    private synchronized void writeData(String json) {
        File tmp = new File(getFilesDir(), "data.json.tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(json.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        } catch (Exception e) {
            return;
        }
        File f = dataFile();
        if (!tmp.renameTo(f)) {
            f.delete();
            tmp.renameTo(f);
        }
    }

    /* ---------- Sicherung ---------- */

    private void pick(Intent i, int req) {
        try {
            lock.expectReturn();
            startActivityForResult(i, req);
        } catch (Exception e) {
            Toast.makeText(this, "Dateiauswahl nicht verfügbar", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int req, int code, Intent data) {
        super.onActivityResult(req, code, data);
        if (req == AppLock.REQ) { lock.onResult(code); return; }
        final Uri u = data == null ? null : data.getData();
        if (code != RESULT_OK || u == null) return;
        new Thread(() -> {
            try {
                if (req == REQ_FOLDER) {
                    Backup.setFolder(this, u);
                    String[] f = Backup.newest(this);
                    js("window.onBackupFolder&&window.onBackupFolder(" + (f == null ? "'',''" : JSONObject.quote(f[0]) + "," + JSONObject.quote(f[1])) + ")");
                } else if (req == REQ_SAVE) {
                    Backup.write(this, u, readData());
                    js("window.onBackupMsg&&window.onBackupMsg('Sicherung gespeichert')");
                } else if (req == REQ_OPEN) {
                    js("window.onBackupFile&&window.onBackupFile(" + JSONObject.quote(Backup.read(this, u)) + ")");
                }
            } catch (Exception e) {
                js("window.onBackupMsg&&window.onBackupMsg('Das hat nicht geklappt. Bitte einen anderen Ort wählen.')");
            }
        }).start();
    }

    /* ---------- Brücke zu JavaScript ---------- */

    private class Bridge {
        @JavascriptInterface
        public String load() { return readData(); }

        @JavascriptInterface
        public void save(String json) { if (json != null) writeData(json); }

        @JavascriptInterface
        public void copy(String text) {
            runOnUiThread(() -> {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("Fixkosten", text));
            });
        }

        @JavascriptInterface
        public String paste() {
            try {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm == null || !cm.hasPrimaryClip()) return "";
                ClipData cd = cm.getPrimaryClip();
                if (cd == null || cd.getItemCount() == 0) return "";
                CharSequence t = cd.getItemAt(0).coerceToText(MainActivity.this);
                return t == null ? "" : t.toString();
            } catch (Exception e) {
                return "";
            }
        }

        @JavascriptInterface
        public void setTheme(final boolean dark) { runOnUiThread(() -> setBars(dark)); }

        @JavascriptInterface
        public void openUrl(String url) { runOnUiThread(() -> openExternal(url)); }

        @JavascriptInterface
        public void schedule(String json) { ReminderScheduler.schedule(getApplicationContext(), json); }

        @JavascriptInterface
        public String notifState() { return MainActivity.this.notifState(); }

        @JavascriptInterface
        public void requestNotif() { runOnUiThread(() -> MainActivity.this.requestNotif()); }

        @JavascriptInterface
        public void openNotifSettings() { runOnUiThread(() -> showNotifSettings()); }

        @JavascriptInterface
        public void trackSet(String json) { Track.setList(getApplicationContext(), json); }

        @JavascriptInterface
        public String trackInfo() { return Track.info(getApplicationContext()); }

        @JavascriptInterface
        public boolean trackKeys(String json) { return Track.setKeys(getApplicationContext(), json); }

        /** minutes: nur prüfen, was so alt ist; id: nur diese Bestellung (leer = alle). */
        @JavascriptInterface
        public void trackCheck(int minutes, String id) {
            Track.check(getApplicationContext(), minutes * 60000L, id, MainActivity::trackChanged);
        }

        @JavascriptInterface
        public String backupInfo() { return Backup.info(MainActivity.this); }

        @JavascriptInterface
        public void backupPick() {
            runOnUiThread(() -> pick(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_FOLDER));
        }

        @JavascriptInterface
        public void backupOff() { Backup.setFolder(MainActivity.this, null); }

        @JavascriptInterface
        public void backupNow() {
            new Thread(() -> {
                String r = Backup.run(MainActivity.this, readData(), true);
                js("window.onBackupMsg&&window.onBackupMsg(" + JSONObject.quote(r.isEmpty() ? "Gesichert" : r) + ")");
            }).start();
        }

        @JavascriptInterface
        public void backupSaveFile() {
            runOnUiThread(() -> pick(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType(Backup.MIME).putExtra(Intent.EXTRA_TITLE, Backup.fileName()), REQ_SAVE));
        }

        @JavascriptInterface
        public void backupOpenFile() {
            runOnUiThread(() -> pick(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("*/*"), REQ_OPEN));
        }

        @JavascriptInterface
        public String lockInfo() {
            return "{\"on\":" + lock.on() + ",\"secure\":" + lock.secure() + ",\"grace\":" + lock.grace() + "}";
        }

        @JavascriptInterface
        public void lockSet(final boolean on) {
            runOnUiThread(() -> lock.set(on, ok -> js("window.onLock&&window.onLock(" + ok + ")")));
        }

        @JavascriptInterface
        public void lockGrace(int seconds) { lock.setGrace(seconds); }

        @JavascriptInterface
        public void testNotif() {
            ReminderScheduler.set(getApplicationContext(), 7, System.currentTimeMillis() + 5000,
                    "Test-Erinnerung", "So sehen deine Erinnerungen aus.");
        }

        @JavascriptInterface
        public void checkUpdate(boolean manual) { MainActivity.this.checkUpdate(manual); }

        @JavascriptInterface
        public void installUpdate(String url) { MainActivity.this.installUpdate(url); }

        @JavascriptInterface
        public String version() {
            try {
                return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            } catch (Exception e) {
                return "";
            }
        }
    }
}
