package io.github.dqot.justputgps;

import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.util.Log;

/**
 * Restarts logging after a reboot or an app update if it was on. Needs "allow all the time":
 * without it the system gives a service started from here no location access.
 */
public final class ResumeReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        if (!Prefs.logging(c)) return;
        boolean allowed = LocationService.hasLocationPermission(c)
                && c.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                        == PackageManager.PERMISSION_GRANTED;
        if (allowed) {
            try {
                LocationService.start(c);
                return;
            } catch (RuntimeException e) {
                Log.w("JPG", "cannot resume logging", e);
            }
        }
        // Leave the setting matching reality, so the tile and screen show "off".
        Prefs.setLogging(c, false);
        LocationService.refreshTile(c);
    }
}
