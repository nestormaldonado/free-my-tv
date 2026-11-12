package io.freemytv;

import android.app.Application;
import android.content.ComponentName;
import android.content.pm.PackageManager;

/** Gives Prefs a context in every process. */
public class App extends Application {
    @Override public void onCreate() {
        super.onCreate();
        Prefs.init(this);
        Place.init(this);
        // FireHomeActivity answers HOME too, for Fire TV. Elsewhere a second home screen in the same app leaves Android
        // without a default one: a ZTE Google TV box (DIGI R2A, Android 14) stayed on FallbackHome, a black screen.
        if (!HomeMode.AMAZON) {
            ComponentName fire = new ComponentName(this, FireHomeActivity.class);
            PackageManager pm = getPackageManager();
            if (pm.getComponentEnabledSetting(fire) != PackageManager.COMPONENT_ENABLED_STATE_DISABLED) {
                pm.setComponentEnabledSetting(fire, PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                        PackageManager.DONT_KILL_APP);
            }
        }
    }
}
