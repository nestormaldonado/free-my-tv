package io.freemytv;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** tools/send_key.py sent TitleServer's password: the server starts in this process (:keys) now. Not exported. */
public class TitleTokenSent extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        try {
            TitleServer.start(context);
        } catch (RuntimeException e) {   // nothing may escape in the Home button's process
            AppLog.w("title server: " + e);
        }
    }
}
