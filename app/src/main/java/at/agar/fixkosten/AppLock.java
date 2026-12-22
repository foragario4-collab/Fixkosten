package at.agar.fixkosten;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** App-Sperre mit Fingerabdruck, Gesicht oder der Displaysperre des Handys. */
final class AppLock {

    static final int REQ = 5160;

    interface Done { void result(boolean ok); }

    private final Activity act;
    private final FrameLayout root;
    private final SharedPreferences prefs;
    private View cover;
    private boolean asking = false;
    private boolean internal = false;
    private long leftAt = 0;
    private Done pending;

    AppLock(Activity act, FrameLayout root) {
        this.act = act;
        this.root = root;
        this.prefs = act.getSharedPreferences("lock", Context.MODE_PRIVATE);
        applyPrivacy();
    }

    boolean on() { return prefs.getBoolean("on", false); }
    int grace() { return prefs.getInt("grace", 60); }
    void setGrace(int seconds) { prefs.edit().putInt("grace", seconds).apply(); }
    boolean locked() { return cover != null; }

    boolean secure() {
        KeyguardManager km = (KeyguardManager) act.getSystemService(Context.KEYGUARD_SERVICE);
        return km != null && km.isDeviceSecure();
    }

    /** Ein- und Ausschalten geht nur nach Bestätigung. */
    void set(final boolean on, final Done done) {
        ask(ok -> {
            if (ok) {
                prefs.edit().putBoolean("on", on).apply();
                applyPrivacy();
            }
            done.result(ok);
        });
    }

    /** Vorschau in der App-Übersicht ausblenden. */
    private void applyPrivacy() {
        if (Build.VERSION.SDK_INT >= 33) act.setRecentsScreenshotEnabled(!on());
        else if (on()) act.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        else act.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
    }

    /** Vor eigenen Systemfenstern (Ordnerauswahl, PIN) aufrufen, damit danach nicht gesperrt wird. */
    void expectReturn() { internal = true; }

    void onCreate(int bg, boolean dark) {
        if (on() && secure()) showCover(bg, dark);
    }

    void onStop() { leftAt = SystemClock.elapsedRealtime(); }

    void onStart(int bg, boolean dark) {
        boolean back = internal;
        internal = false;
        if (back || leftAt == 0 || locked() || !on() || !secure()) return;
        if (SystemClock.elapsedRealtime() - leftAt >= grace() * 1000L) showCover(bg, dark);
    }

    void onResume() {
        if (locked() && !asking) unlock();
    }

    private void unlock() {
        if (!secure()) { hideCover(); return; } // Displaysperre wurde entfernt: nicht aussperren
        ask(ok -> { if (ok) hideCover(); });
    }

    private void ask(Done done) {
        if (asking) return;
        if (!secure()) { done.result(false); return; }
        asking = true;
        pending = done;
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                BiometricPrompt p = new BiometricPrompt.Builder(act)
                        .setTitle("Organizer entsperren")
                        .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK
                                | BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                        .setConfirmationRequired(false)
                        .build();
                p.authenticate(new CancellationSignal(), act.getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
                    @Override
                    public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult r) { finish(true); }

                    @Override
                    public void onAuthenticationError(int code, CharSequence msg) { finish(false); }
                });
                return;
            } catch (Exception ignored) {
                // Fällt auf die normale Displaysperre zurück
            }
        }
        askCredential();
    }

    @SuppressWarnings("deprecation")
    private void askCredential() {
        KeyguardManager km = (KeyguardManager) act.getSystemService(Context.KEYGUARD_SERVICE);
        Intent i = km == null ? null : km.createConfirmDeviceCredentialIntent("Organizer", "Zum Entsperren bestätigen");
        if (i == null) { finish(false); return; }
        expectReturn();
        act.startActivityForResult(i, REQ);
    }

    void onResult(int code) { finish(code == Activity.RESULT_OK); }

    private void finish(boolean ok) {
        Done d = pending;
        pending = null;
        // Kurz warten, sonst fragt onResume nach einem Abbruch sofort noch einmal
        root.postDelayed(() -> asking = false, ok ? 0 : 600);
        if (d != null) d.result(ok);
    }

    private int dp(float v) { return Math.round(v * act.getResources().getDisplayMetrics().density); }

    private void showCover(int bg, boolean dark) {
        if (cover != null) return;
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackgroundColor(bg);
        box.setClickable(true);
        box.setFocusable(true);

        ImageView icon = new ImageView(act);
        icon.setImageResource(R.drawable.ic_lock);
        icon.setColorFilter(dark ? Color.WHITE : Color.BLACK);
        box.addView(icon, new LinearLayout.LayoutParams(dp(56), dp(56)));

        TextView t = new TextView(act);
        t.setText("Organizer ist gesperrt");
        t.setTextSize(22);
        t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        t.setTextColor(dark ? Color.WHITE : Color.BLACK);
        t.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lt = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lt.topMargin = dp(18);
        box.addView(t, lt);

        TextView b = new TextView(act);
        b.setText("Entsperren");
        b.setTextSize(17);
        b.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        b.setTextColor(Color.WHITE);
        b.setGravity(Gravity.CENTER);
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.rgb(0x00, 0x7A, 0xFF));
        g.setCornerRadius(dp(12));
        b.setBackground(g);
        b.setOnClickListener(v -> { if (!asking) unlock(); });
        LinearLayout.LayoutParams lb = new LinearLayout.LayoutParams(dp(220), dp(50));
        lb.topMargin = dp(28);
        box.addView(b, lb);

        cover = box;
        root.addView(box, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        View first = root.getChildAt(0);
        if (first != box) first.setVisibility(View.INVISIBLE);
    }

    private void hideCover() {
        if (cover == null) return;
        root.getChildAt(0).setVisibility(View.VISIBLE);
        root.removeView(cover);
        cover = null;
    }
}
