package io.github.dqot.justputgps;

import android.content.Context;
import android.content.SharedPreferences;

/** User settings, all in one SharedPreferences file. */
final class Prefs {
    static final int MODE_BALANCED = 0;
    static final int MODE_GPS = 1;

    private Prefs() {}

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    /** Recording mode: {@link #MODE_BALANCED} (default, Wi-Fi/cell) or {@link #MODE_GPS}. */
    static int mode(Context c) { return sp(c).getInt("mode", MODE_BALANCED); }
    static void setMode(Context c, int v) { sp(c).edit().putInt("mode", v).apply(); }

    static String modeLabel(Context c) {
        return c.getString(mode(c) == MODE_GPS ? R.string.mode_gps : R.string.mode_balanced);
    }

    /** Whether the user wants logging on. The service follows this. */
    static boolean logging(Context c) { return sp(c).getBoolean("logging", false); }
    static void setLogging(Context c, boolean v) { sp(c).edit().putBoolean("logging", v).apply(); }

    /** Minutes added to the photo's capture time before matching (fixes a wrong camera clock or time zone). */
    static int offsetMin(Context c) { return sp(c).getInt("offset_min", 0); }
    static void setOffsetMin(Context c, int v) { sp(c).edit().putInt("offset_min", v).apply(); }

    /** A photo further than this from every recorded point is left untagged. */
    static int maxGapMin(Context c) { return sp(c).getInt("max_gap_min", 30); }
    static void setMaxGapMin(Context c, int v) { sp(c).edit().putInt("max_gap_min", v).apply(); }

    /** Also replace a location the photo already has. */
    static boolean overwrite(Context c) { return sp(c).getBoolean("overwrite", false); }
    static void setOverwrite(Context c, boolean v) { sp(c).edit().putBoolean("overwrite", v).apply(); }

    /** Recorded points older than this many days are deleted. 0 keeps everything. */
    static int retentionDays(Context c) { return sp(c).getInt("retention_days", 365); }
    static void setRetentionDays(Context c, int v) { sp(c).edit().putInt("retention_days", v).apply(); }

    static long lastPrune(Context c) { return sp(c).getLong("last_prune", 0); }
    static void setLastPrune(Context c, long v) { sp(c).edit().putLong("last_prune", v).apply(); }

    /** Cutoff time for the current retention, or -1 when everything is kept. */
    static long retentionCutoff(Context c) {
        int days = retentionDays(c);
        return days <= 0 ? -1 : System.currentTimeMillis() - days * 86_400_000L;
    }

    /** Daily check for a new GitHub release (see {@link UpdateCheck}). On by default. */
    static boolean updateCheck(Context c) { return sp(c).getBoolean("update_check", true); }
    static void setUpdateCheck(Context c, boolean v) { sp(c).edit().putBoolean("update_check", v).apply(); }

    /** SAF tree URI of the folder that receives photos (e.g. Download/Quick Share). */
    static String folder(Context c) { return sp(c).getString("folder", null); }
    static void setFolder(Context c, String v) { sp(c).edit().putString("folder", v).apply(); }
}
