package io.github.dqot.justputgps;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.location.LocationRequest;
import android.os.CancellationSignal;
import android.os.IBinder;
import android.service.quicksettings.TileService;
import android.util.Log;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Foreground service that records the phone's location into {@link TrackDb}.
 *
 * Balanced mode asks the fused provider for Wi-Fi/cell accuracy (about 100 m) every few minutes and
 * lets the chip batch fixes, so the CPU can sleep between deliveries. GPS mode asks for high
 * accuracy more often. Both skip fixes while the phone has not moved much.
 */
public final class LocationService extends Service {
    private static final String TAG = "JPG";
    private static final String CHANNEL = "logging";
    private static final int NOTIF_ID = 1;
    static final String ACTION_STOP = "io.github.dqot.justputgps.STOP";

    /** Fixes worse than this are noise for photo tagging. */
    private static final float MAX_ACCURACY_M = 1000f;

    /**
     * A fix is stored when the phone moved this far since the last stored point, or when this much
     * time passed. The time rule keeps a point every few minutes while staying in one place, so a
     * photo taken there hours later still has a nearby point on both sides. The system computes a
     * fix every interval either way, so filtering here instead of in the request costs no battery.
     */
    private static final float MIN_MOVE_BALANCED_M = 50f;
    private static final float MIN_MOVE_GPS_M = 15f;
    static final long HEARTBEAT_MS = 10 * 60_000L;

    private TrackDb.Point lastSaved; // only touched on io
    private float minMoveM;

    private LocationManager lm;
    private LocationListener listener;
    private ExecutorService io;
    private NotificationManager nm;

    static void start(Context c) {
        Prefs.setLogging(c, true);
        c.startForegroundService(new Intent(c, LocationService.class));
        refreshTile(c);
    }

    static void stop(Context c) {
        Prefs.setLogging(c, false);
        c.stopService(new Intent(c, LocationService.class));
        refreshTile(c);
    }

    static boolean hasLocationPermission(Context c) {
        return c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
    }

    static void refreshTile(Context c) {
        TileService.requestListeningState(c, new ComponentName(c, LoggingTile.class));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        lm = getSystemService(LocationManager.class);
        nm = getSystemService(NotificationManager.class);
        io = Executors.newSingleThreadExecutor();
        nm.createNotificationChannel(new NotificationChannel(
                CHANNEL, getString(R.string.channel_logging), NotificationManager.IMPORTANCE_LOW));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            startForeground(NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
        } catch (RuntimeException e) {
            // E.g. a sticky restart in the background without "allow all the time".
            Log.w(TAG, "cannot start in foreground", e);
            Prefs.setLogging(this, false);
            refreshTile(this);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stop(this);
            return START_NOT_STICKY;
        }
        if (!Prefs.logging(this) || !hasLocationPermission(this)) {
            Prefs.setLogging(this, false);
            stopSelf();
            return START_NOT_STICKY;
        }
        requestUpdates();
        return START_STICKY;
    }

    private void requestUpdates() {
        if (listener != null) lm.removeUpdates(listener);
        boolean gps = Prefs.mode(this) == Prefs.MODE_GPS;
        minMoveM = gps ? MIN_MOVE_GPS_M : MIN_MOVE_BALANCED_M;

        LocationRequest req = gps
                ? new LocationRequest.Builder(30_000L)
                        .setQuality(LocationRequest.QUALITY_HIGH_ACCURACY)
                        .setMaxUpdateDelayMillis(5 * 60_000L)
                        .build()
                : new LocationRequest.Builder(3 * 60_000L)
                        .setQuality(LocationRequest.QUALITY_BALANCED_POWER_ACCURACY)
                        .setMaxUpdateDelayMillis(15 * 60_000L)
                        .build();

        String provider;
        if (lm.hasProvider(LocationManager.FUSED_PROVIDER)) provider = LocationManager.FUSED_PROVIDER;
        else provider = gps ? LocationManager.GPS_PROVIDER : LocationManager.NETWORK_PROVIDER;

        listener = new LocationListener() {
            @Override
            public void onLocationChanged(Location l) {
                save(Collections.singletonList(l));
            }

            @Override
            public void onLocationChanged(List<Location> ls) {
                save(ls);
            }
        };
        try {
            lm.requestLocationUpdates(provider, req, io, listener);
            // Batching can hold back the first fix for up to the max delay, so take one right away.
            final String p = provider;
            lm.getCurrentLocation(provider, req, new CancellationSignal(), io, l -> {
                if (l == null) {
                    Location last = lm.getLastKnownLocation(p);
                    long age = last == null ? Long.MAX_VALUE : System.currentTimeMillis() - last.getTime();
                    Log.i(TAG, "no current fix, last known age " + (age / 1000) + "s");
                    if (age <= 10 * 60_000L) l = last;
                }
                if (l != null) save(Collections.singletonList(l));
            });
            Log.i(TAG, "logging via " + provider + (gps ? " (gps)" : " (balanced)"));
        } catch (SecurityException e) {
            Log.w(TAG, "no location permission", e);
            stop(this);
        }
    }

    /** Runs on {@link #io}. */
    private void save(List<Location> ls) {
        List<TrackDb.Point> pts = new ArrayList<>(ls.size());
        TimeZone tz = TimeZone.getDefault();
        if (lastSaved == null) lastSaved = TrackDb.get(this).last();
        for (Location l : ls) {
            if (l.hasAccuracy() && l.getAccuracy() > MAX_ACCURACY_M) continue;
            long t = l.getTime();
            TrackDb.Point p = new TrackDb.Point(t, l.getLatitude(), l.getLongitude(),
                    l.hasAccuracy() ? l.getAccuracy() : 0f, tz.getOffset(t) / 60_000);
            boolean keep = lastSaved == null
                    || t - lastSaved.time >= HEARTBEAT_MS
                    || Matcher.meters(lastSaved, p) >= minMoveM;
            if (keep && (lastSaved == null || t > lastSaved.time)) {
                pts.add(p);
                lastSaved = p;
            }
        }
        Log.i(TAG, "got " + ls.size() + " fixes, kept " + pts.size());
        if (pts.isEmpty()) return;
        TrackDb.get(this).insert(pts, "phone");
        TrackDb.pruneIfDue(this);
        nm.notify(NOTIF_ID, buildNotification());
    }

    private Notification buildNotification() {
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, LocationService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_pin)
                .setContentTitle(getString(R.string.notif_title, Prefs.modeLabel(this)))
                .setContentText(statusLine(this))
                .setOngoing(true)
                .setShowWhen(false)
                .setContentIntent(open)
                .addAction(new Notification.Action.Builder(
                        Icon.createWithResource(this, R.drawable.ic_pin), getString(R.string.action_stop), stop).build())
                .build();
    }

    /** "Today: 12 · last 11/26 14:05 (±30m)". Touches the database, keep off the main thread when possible. */
    static String statusLine(Context c) {
        TrackDb db = TrackDb.get(c);
        Calendar midnight = Calendar.getInstance();
        midnight.set(Calendar.HOUR_OF_DAY, 0);
        midnight.set(Calendar.MINUTE, 0);
        midnight.set(Calendar.SECOND, 0);
        midnight.set(Calendar.MILLISECOND, 0);
        int today = db.countSince(midnight.getTimeInMillis());
        TrackDb.Point last = db.last();
        String s = c.getString(R.string.status_today, today);
        if (last != null) {
            s += c.getString(R.string.status_last, new SimpleDateFormat("M/d HH:mm", Locale.ROOT).format(last.time));
            if (last.acc > 0) s += " (±" + Math.round(last.acc) + "m)";
        }
        return s;
    }

    @Override
    public void onDestroy() {
        if (listener != null) lm.removeUpdates(listener);
        io.shutdown();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
