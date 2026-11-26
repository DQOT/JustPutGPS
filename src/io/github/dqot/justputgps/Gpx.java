package io.github.dqot.justputgps;

import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** GPX 1.1 export and import, for backup and for tracks recorded by other apps. */
final class Gpx {
    private Gpx() {}

    static void write(OutputStream out, List<TrackDb.Point> pts) throws IOException {
        Writer w = new OutputStreamWriter(out, StandardCharsets.UTF_8);
        w.write("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        w.write("<gpx version=\"1.1\" creator=\"JustPutGPS\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n");
        w.write("  <trk><name>JustPutGPS</name><trkseg>\n");
        for (TrackDb.Point p : pts) {
            w.write(String.format(Locale.ROOT,
                    "    <trkpt lat=\"%.7f\" lon=\"%.7f\"><time>%s</time></trkpt>\n",
                    p.lat, p.lon, Instant.ofEpochMilli(p.time)));
        }
        w.write("  </trkseg></trk>\n</gpx>\n");
        w.flush();
    }

    /** Reads every trkpt, rtept and wpt that has a time. */
    static List<TrackDb.Point> read(InputStream in) throws Exception {
        XmlPullParser x = Xml.newPullParser();
        x.setInput(in, null);
        List<TrackDb.Point> out = new ArrayList<>();
        Double lat = null, lon = null;
        Long time = null;
        boolean inPoint = false;
        for (int ev = x.getEventType(); ev != XmlPullParser.END_DOCUMENT; ev = x.next()) {
            if (ev == XmlPullParser.START_TAG) {
                String n = x.getName();
                if (isPoint(n)) {
                    inPoint = true;
                    lat = parseD(x.getAttributeValue(null, "lat"));
                    lon = parseD(x.getAttributeValue(null, "lon"));
                    time = null;
                } else if (inPoint && "time".equals(n)) {
                    time = parseTime(x.nextText());
                }
            } else if (ev == XmlPullParser.END_TAG && isPoint(x.getName())) {
                if (lat != null && lon != null && time != null) {
                    out.add(new TrackDb.Point(time, lat, lon, 0f, null));
                }
                inPoint = false;
            }
        }
        return out;
    }

    private static boolean isPoint(String n) {
        return "trkpt".equals(n) || "rtept".equals(n) || "wpt".equals(n);
    }

    private static Double parseD(String s) {
        try {
            return s == null ? null : Double.parseDouble(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** ISO 8601 with Z, with an offset, or without either (taken as UTC). */
    static Long parseTime(String s) {
        s = s.trim();
        try {
            return OffsetDateTime.parse(s).toInstant().toEpochMilli();
        } catch (Exception ignored) {}
        try {
            return LocalDateTime.parse(s).toInstant(ZoneOffset.UTC).toEpochMilli();
        } catch (Exception ignored) {}
        return null;
    }
}
