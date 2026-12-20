package at.agar.fixkosten;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

/** Plant die Erinnerungen (Termine, Zahlungen, Schulden) als Alarme ein. */
public final class ReminderScheduler {

    static final String ACTION = "at.agar.fixkosten.REMIND";
    private static final String PREFS = "reminders";
    private static final String KEY = "list";

    private ReminderScheduler() { }

    /** Ersetzt alle geplanten Erinnerungen durch die neue Liste (JSON-Array aus der Oberfläche). */
    static synchronized void schedule(Context ctx, String json) {
        JSONArray next;
        try {
            next = new JSONArray(json == null ? "[]" : json);
        } catch (Exception e) {
            return;
        }
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        try {
            JSONArray old = new JSONArray(p.getString(KEY, "[]"));
            for (int i = 0; i < old.length(); i++) {
                JSONObject r = old.optJSONObject(i);
                if (r != null) cancel(ctx, r.optInt("id", 0));
            }
        } catch (Exception ignored) { }
        p.edit().putString(KEY, next.toString()).apply();
        setAll(ctx, next);
    }

    /** Nach Neustart oder App-Update: gespeicherte Erinnerungen wieder einplanen. */
    static synchronized void restore(Context ctx) {
        try {
            SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            setAll(ctx, new JSONArray(p.getString(KEY, "[]")));
        } catch (Exception ignored) { }
    }

    private static void setAll(Context ctx, JSONArray arr) {
        long now = System.currentTimeMillis();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject r = arr.optJSONObject(i);
            if (r == null) continue;
            long at = r.optLong("at", 0L);
            if (at <= now) continue;
            set(ctx, r.optInt("id", 0), at, r.optString("title", "Erinnerung"), r.optString("text", ""));
        }
    }

    private static Intent intent(Context ctx) {
        Intent i = new Intent(ctx, ReminderReceiver.class);
        i.setAction(ACTION);
        return i;
    }

    static void set(Context ctx, int id, long at, String title, String text) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        Intent i = intent(ctx);
        i.putExtra("id", id);
        i.putExtra("title", title);
        i.putExtra("text", text);
        PendingIntent pi = PendingIntent.getBroadcast(ctx, id, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        try {
            if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            }
        } catch (SecurityException e) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
        }
    }

    static void cancel(Context ctx, int id) {
        PendingIntent pi = PendingIntent.getBroadcast(ctx, id, intent(ctx),
                PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE);
        if (pi == null) return;
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am != null) am.cancel(pi);
        pi.cancel();
    }
}
