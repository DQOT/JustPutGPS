package io.github.dqot.justputgps;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/** Writes the recorded location into JPEG EXIF, matched by capture time. */
final class Tagger {
    private static final DateTimeFormatter EXIF_TIME = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss");
    private static final DateTimeFormatter GPS_DATE = DateTimeFormatter.ofPattern("yyyy:MM:dd");
    private static final DateTimeFormatter GPS_TIME = DateTimeFormatter.ofPattern("HH:mm:ss");
    static final String COPY_DIR = Environment.DIRECTORY_PICTURES + "/JustPutGPS";

    private final Context c;
    private final ContentResolver cr;
    private final TrackDb db;
    private final long offsetMs, maxGapMs;
    private final boolean overwrite;

    int tagged, skipped;

    Tagger(Context c) {
        this.c = c;
        this.cr = c.getContentResolver();
        this.db = TrackDb.get(c);
        this.offsetMs = Prefs.offsetMin(c) * 60_000L;
        this.maxGapMs = Prefs.maxGapMin(c) * 60_000L;
        this.overwrite = Prefs.overwrite(c);
    }

    /** What to do with one photo: a location to write, or why not. */
    private static final class Decision {
        Matcher.Result r;
        long utc;
        String skip;
    }

    /**
     * Tags one photo in place. When the photo cannot be written (e.g. a read-only share from
     * another app) and {@code allowCopy} is set, saves a tagged copy to Pictures/JustPutGPS.
     * Returns a one-line report.
     */
    String process(Uri uri, boolean allowCopy) {
        String name = displayName(uri);
        try (ParcelFileDescriptor pfd = cr.openFileDescriptor(uri, "rw")) {
            ExifInterface ex = new ExifInterface(pfd.getFileDescriptor());
            Decision d = decide(ex);
            if (d.skip != null) return skip(name, d.skip);
            write(ex, d);
            return done(name, d, "");
        } catch (SecurityException | IOException | IllegalArgumentException | UnsupportedOperationException e) {
            if (!allowCopy) return skip(name, c.getString(R.string.skip_not_writable, e.getMessage()));
        }

        // Read-only source: check first, so nothing is copied for a photo that will not match.
        Decision d;
        try (ParcelFileDescriptor pfd = cr.openFileDescriptor(uri, "r")) {
            d = decide(new ExifInterface(pfd.getFileDescriptor()));
        } catch (Exception e) {
            return skip(name, c.getString(R.string.skip_read_failed, e.getMessage()));
        }
        if (d.skip != null) return skip(name, d.skip);

        Uri copy = null;
        try {
            copy = copyToPictures(uri, name);
            try (ParcelFileDescriptor pfd = cr.openFileDescriptor(copy, "rw")) {
                write(new ExifInterface(pfd.getFileDescriptor()), d);
            }
            ContentValues v = new ContentValues();
            v.put(MediaStore.Images.Media.IS_PENDING, 0);
            cr.update(copy, v, null, null);
            return done(name, d, c.getString(R.string.copy_saved, COPY_DIR));
        } catch (Exception e) {
            if (copy != null) cr.delete(copy, null, null);
            return skip(name, c.getString(R.string.skip_copy_failed, e.getMessage()));
        }
    }

    /** Tags every JPEG directly inside a SAF folder (not subfolders). */
    List<String> processFolder(Uri tree) {
        List<String> log = new ArrayList<>();
        String docId = DocumentsContract.getTreeDocumentId(tree);
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId);
        String[] cols = {
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE};
        List<Uri> files = new ArrayList<>();
        try (Cursor cur = cr.query(children, cols, null, null, null)) {
            while (cur != null && cur.moveToNext()) {
                String name = cur.getString(1).toLowerCase(Locale.ROOT);
                if ("image/jpeg".equals(cur.getString(2)) || name.endsWith(".jpg") || name.endsWith(".jpeg")) {
                    files.add(DocumentsContract.buildDocumentUriUsingTree(tree, cur.getString(0)));
                }
            }
        }
        for (Uri f : files) log.add(process(f, false));
        return log;
    }

    private Decision decide(ExifInterface ex) {
        Decision d = new Decision();
        if (!overwrite && ex.getLatLong(new float[2])) {
            d.skip = c.getString(R.string.skip_has_gps);
            return d;
        }
        Long utc = captureUtc(ex);
        if (utc == null) {
            d.skip = c.getString(R.string.skip_no_time);
            return d;
        }
        d.utc = utc + offsetMs;
        d.r = Matcher.locate(db, d.utc, maxGapMs);
        if (d.r == null) d.skip = c.getString(R.string.skip_no_track);
        return d;
    }

    private static void write(ExifInterface ex, Decision d) throws IOException {
        ex.setAttribute(ExifInterface.TAG_GPS_VERSION_ID, "2,3,0,0");
        ex.setAttribute(ExifInterface.TAG_GPS_LATITUDE, dms(d.r.lat));
        ex.setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, d.r.lat >= 0 ? "N" : "S");
        ex.setAttribute(ExifInterface.TAG_GPS_LONGITUDE, dms(d.r.lon));
        ex.setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, d.r.lon >= 0 ? "E" : "W");
        LocalDateTime t = LocalDateTime.ofInstant(Instant.ofEpochMilli(d.utc), ZoneOffset.UTC);
        ex.setAttribute(ExifInterface.TAG_GPS_DATESTAMP, t.format(GPS_DATE));
        ex.setAttribute(ExifInterface.TAG_GPS_TIMESTAMP, t.format(GPS_TIME));
        ex.saveAttributes();
    }

    /**
     * Capture time in UTC. Uses the photo's own UTC offset when it has one. Otherwise the camera's
     * local time is read in the time zone the phone was in around then (recorded with each point),
     * falling back to the phone's current time zone.
     */
    private Long captureUtc(ExifInterface ex) {
        String s = ex.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL);
        if (s == null) s = ex.getAttribute(ExifInterface.TAG_DATETIME);
        if (s == null) return null;
        long local;
        try {
            local = LocalDateTime.parse(s.trim(), EXIF_TIME).toInstant(ZoneOffset.UTC).toEpochMilli();
        } catch (Exception e) {
            return null;
        }
        String off = ex.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL);
        if (off == null) off = ex.getAttribute(ExifInterface.TAG_OFFSET_TIME);
        Integer offMin = parseOffset(off);
        if (offMin != null) return local - offMin * 60_000L;

        long guess = local - TimeZone.getDefault().getOffset(local);
        TrackDb.Point p = db.nearest(guess);
        if (p != null && p.tzMin != null) return local - p.tzMin * 60_000L;
        return guess;
    }

    /** 37.5665 to "37/1,33/1,59400/1000" (degrees, minutes, seconds as EXIF rationals). */
    static String dms(double v) {
        v = Math.abs(v);
        int deg = (int) v;
        double m = (v - deg) * 60;
        int min = (int) m;
        long secMilli = Math.round((m - min) * 60 * 1000);
        if (secMilli >= 60_000) { secMilli -= 60_000; min++; }
        if (min >= 60) { min -= 60; deg++; }
        return deg + "/1," + min + "/1," + secMilli + "/1000";
    }

    /** "+09:00" to 540. */
    static Integer parseOffset(String s) {
        if (s == null) return null;
        s = s.trim();
        if (!s.matches("[+-]\\d{2}:?\\d{2}")) return null;
        int sign = s.charAt(0) == '-' ? -1 : 1;
        String digits = s.substring(1).replace(":", "");
        return sign * (Integer.parseInt(digits.substring(0, 2)) * 60 + Integer.parseInt(digits.substring(2)));
    }

    private Uri copyToPictures(Uri src, String name) throws IOException {
        ContentValues v = new ContentValues();
        v.put(MediaStore.Images.Media.DISPLAY_NAME, name);
        v.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
        v.put(MediaStore.Images.Media.RELATIVE_PATH, COPY_DIR);
        v.put(MediaStore.Images.Media.IS_PENDING, 1);
        Uri dst = cr.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), v);
        if (dst == null) throw new IOException("MediaStore insert failed");
        try (InputStream in = cr.openInputStream(src); OutputStream out = cr.openOutputStream(dst)) {
            if (in == null || out == null) throw new IOException("cannot open streams");
            byte[] buf = new byte[64 * 1024];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
        } catch (IOException e) {
            cr.delete(dst, null, null);
            throw e;
        }
        return dst;
    }

    private String displayName(Uri uri) {
        try (Cursor cur = cr.query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cur != null && cur.moveToFirst() && cur.getString(0) != null) return cur.getString(0);
        } catch (Exception ignored) {}
        String last = uri.getLastPathSegment();
        return last != null ? last : uri.toString();
    }

    private String done(String name, Decision d, String extra) {
        tagged++;
        return String.format(Locale.ROOT, c.getString(R.string.tag_done),
                name, d.r.lat, d.r.lon, c.getString(d.r.how), Math.round(d.r.gapMs / 60_000.0), extra);
    }

    private String skip(String name, String why) {
        skipped++;
        return "· " + name + "  " + why;
    }
}
