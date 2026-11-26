package io.github.dqot.justputgps;

/** Finds where the phone was at a given moment, from the recorded track. */
final class Matcher {

    static final class Result {
        final double lat, lon;
        final long gapMs;   // distance in time to the closest recorded point
        final int how;      // R.string.how_*

        Result(double lat, double lon, long gapMs, int how) {
            this.lat = lat;
            this.lon = lon;
            this.gapMs = gapMs;
            this.how = how;
        }
    }

    /**
     * Two points this close together count as "stayed in place", so the photo between them is
     * tagged even when they are hours apart. Logging skips fixes while the phone does not move,
     * which leaves exactly such long gaps.
     */
    private static final double STAY_RADIUS_M = 300;
    private static final long STAY_MAX_MS = 12 * 3600_000L;

    private Matcher() {}

    static Result locate(TrackDb db, long utc, long maxGapMs) {
        TrackDb.Point a = db.before(utc), b = db.after(utc);
        if (a != null && b != null) {
            long ga = utc - a.time, gb = b.time - utc, span = b.time - a.time;
            boolean stayed = span <= STAY_MAX_MS && meters(a, b) <= STAY_RADIUS_M;
            if (stayed || (ga <= maxGapMs && gb <= maxGapMs)) {
                double f = span == 0 ? 0 : (double) ga / span;
                return new Result(a.lat + (b.lat - a.lat) * f, a.lon + (b.lon - a.lon) * f,
                        Math.min(ga, gb), stayed ? R.string.how_stayed : R.string.how_interpolated);
            }
        }
        TrackDb.Point n = a == null ? b : b == null ? a : (utc - a.time <= b.time - utc ? a : b);
        if (n == null) return null;
        long gap = Math.abs(utc - n.time);
        return gap <= maxGapMs ? new Result(n.lat, n.lon, gap, R.string.how_nearest) : null;
    }

    static double meters(TrackDb.Point a, TrackDb.Point b) {
        double r = 6_371_000, p1 = Math.toRadians(a.lat), p2 = Math.toRadians(b.lat);
        double dp = p2 - p1, dl = Math.toRadians(b.lon - a.lon);
        double h = Math.sin(dp / 2) * Math.sin(dp / 2)
                + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2);
        return 2 * r * Math.asin(Math.sqrt(h));
    }
}
