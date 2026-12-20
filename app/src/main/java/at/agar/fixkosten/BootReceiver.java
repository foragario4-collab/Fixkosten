package at.agar.fixkosten;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Plant nach einem Neustart oder App-Update alle Erinnerungen neu. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        ReminderScheduler.restore(context.getApplicationContext());
    }
}
