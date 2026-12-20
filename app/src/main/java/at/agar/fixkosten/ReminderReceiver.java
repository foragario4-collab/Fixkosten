package at.agar.fixkosten;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;

/** Zeigt eine Erinnerung als Mitteilung an. */
public class ReminderReceiver extends BroadcastReceiver {

    static final String CHANNEL = "erinnerungen";

    @Override
    public void onReceive(Context context, Intent intent) {
        show(context,
                intent.getIntExtra("id", 1),
                intent.getStringExtra("title"),
                intent.getStringExtra("text"));
    }

    static void show(Context ctx, int id, String title, String text) {
        if (Build.VERSION.SDK_INT >= 33
                && ctx.checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Erinnerungen", NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("Termine, Zahlungen und Schulden");
            nm.createNotificationChannel(ch);
        }
        String t = (title == null || title.isEmpty()) ? "Erinnerung" : title;
        String x = text == null ? "" : text;

        Intent open = new Intent(ctx, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(ctx, id, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification n = new Notification.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_notif)
                .setContentTitle(t)
                .setContentText(x)
                .setStyle(new Notification.BigTextStyle().bigText(x))
                .setColor(0xFF34C759)
                .setAutoCancel(true)
                .setShowWhen(true)
                .setContentIntent(pi)
                .build();
        nm.notify(id, n);
    }
}
