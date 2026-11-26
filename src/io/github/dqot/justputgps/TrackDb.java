package io.github.dqot.justputgps;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.List;

/** Recorded locations. One row per fix, keyed by its UTC time. */
final class TrackDb extends SQLiteOpenHelper {

    static final class Point {
        long time;      // UTC millis
        double lat, lon;
        float acc;      // meters, 0 when unknown
        Integer tzMin;  // phone's UTC offset at that moment, null for imported points

        Point(long time, double lat, double lon, float acc, Integer tzMin) {
            this.time = time;
            this.lat = lat;
            this.lon = lon;
            this.acc = acc;
            this.tzMin = tzMin;
        }
    }

    private static final String COLS = "time, lat, lon, acc, tz";
    private static TrackDb instance;

    static synchronized TrackDb get(Context c) {
        if (instance == null) instance = new TrackDb(c.getApplicationContext());
        return instance;
    }

    private TrackDb(Context c) {
        super(c, "track.db", null, 1);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE pt (time INTEGER PRIMARY KEY, lat REAL NOT NULL, lon REAL NOT NULL,"
                + " acc REAL, tz INTEGER, src TEXT)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldV, int newV) {}

    /** Inserts points; a point at a time that already exists is ignored. Returns how many were new. */
    int insert(List<Point> pts, String src) {
        SQLiteDatabase db = getWritableDatabase();
        int added = 0;
        db.beginTransaction();
        try {
            ContentValues v = new ContentValues();
            for (Point p : pts) {
                v.clear();
                v.put("time", p.time);
                v.put("lat", p.lat);
                v.put("lon", p.lon);
                v.put("acc", p.acc);
                if (p.tzMin != null) v.put("tz", p.tzMin);
                v.put("src", src);
                if (db.insertWithOnConflict("pt", null, v, SQLiteDatabase.CONFLICT_IGNORE) != -1) added++;
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        return added;
    }

    /** Latest point at or before {@code t}. */
    Point before(long t) {
        return one("SELECT " + COLS + " FROM pt WHERE time <= ? ORDER BY time DESC LIMIT 1", t);
    }

    /** Earliest point at or after {@code t}. */
    Point after(long t) {
        return one("SELECT " + COLS + " FROM pt WHERE time >= ? ORDER BY time ASC LIMIT 1", t);
    }

    Point nearest(long t) {
        Point a = before(t), b = after(t);
        if (a == null) return b;
        if (b == null) return a;
        return (t - a.time) <= (b.time - t) ? a : b;
    }

    Point last() {
        return before(Long.MAX_VALUE);
    }

    int countSince(long t) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT COUNT(*) FROM pt WHERE time >= ?", new String[]{Long.toString(t)})) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        }
    }

    int count() {
        return countSince(Long.MIN_VALUE);
    }

    int countBefore(long t) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT COUNT(*) FROM pt WHERE time < ?", new String[]{Long.toString(t)})) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        }
    }

    int deleteBefore(long t) {
        return getWritableDatabase().delete("pt", "time < ?", new String[]{Long.toString(t)});
    }

    int deleteAll() {
        int n = getWritableDatabase().delete("pt", "1", null);
        getWritableDatabase().execSQL("VACUUM");
        return n;
    }

    /** Deletes points past the retention period, at most once a day. Returns how many were deleted. */
    static int pruneIfDue(Context c) {
        long now = System.currentTimeMillis();
        if (now - Prefs.lastPrune(c) < 86_400_000L) return 0;
        Prefs.setLastPrune(c, now);
        long cutoff = Prefs.retentionCutoff(c);
        return cutoff < 0 ? 0 : get(c).deleteBefore(cutoff);
    }

    List<Point> all() {
        List<Point> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery("SELECT " + COLS + " FROM pt ORDER BY time", null)) {
            while (c.moveToNext()) out.add(read(c));
        }
        return out;
    }

    private Point one(String sql, long arg) {
        try (Cursor c = getReadableDatabase().rawQuery(sql, new String[]{Long.toString(arg)})) {
            return c.moveToFirst() ? read(c) : null;
        }
    }

    private static Point read(Cursor c) {
        return new Point(c.getLong(0), c.getDouble(1), c.getDouble(2), c.getFloat(3),
                c.isNull(4) ? null : c.getInt(4));
    }
}
