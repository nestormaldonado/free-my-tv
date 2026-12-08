package io.freemytv;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * TitleServer (in the key service's process) changed the Netflix series at the end of the shelf: the home screen in
 * :home reads it again now, so a series sent from a phone shows without a Home press. Not exported.
 */
public class TitleSent extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        try {
            HomeView.titleSent();
        } catch (RuntimeException e) {   // never a crash here: :home's watchdog counts it as the home screen's
            AppLog.w("sent title: " + e);
        }
    }
}
