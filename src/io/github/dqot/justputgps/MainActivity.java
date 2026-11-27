package io.github.dqot.justputgps;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.InputStream;
import java.io.OutputStream;
import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** One screen: logging on/off and mode, tagging settings, GPX import/export, and a log. */
public final class MainActivity extends Activity {
    static final String ACTION_START_LOGGING = "io.github.dqot.justputgps.START_LOGGING";

    private static final int REQ_PERM_START = 1;
    private static final int REQ_PERM_BACKGROUND = 2;
    private static final int REQ_PERM_NOTIFY = 3;
    private static final int REQ_FOLDER = 10;
    private static final int REQ_EXPORT = 11;
    private static final int REQ_IMPORT = 12;

    private final ExecutorService bg = Executors.newSingleThreadExecutor();

    private static final int[] KEEP_DAYS = {90, 365, 0};
    private static final int[] KEEP_LABELS = {R.string.keep_3m, R.string.keep_1y, R.string.keep_forever};

    private TextView status, permission, folder, trackInfo, log;
    private Button toggle, background;
    private RadioButton balanced, gps;
    private EditText offset, maxGap;
    private CheckBox overwrite;
    private ScrollView scroll;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        buildUi();
        handleIntent(getIntent());
        UpdateCheck.schedule(this);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    @Override
    protected void onPause() {
        saveTagSettings();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        bg.shutdown();
        super.onDestroy();
    }

    // ---- intents -------------------------------------------------------------------------------

    private void handleIntent(Intent i) {
        if (i == null) return;
        String a = i.getAction();
        if (ACTION_START_LOGGING.equals(a)) {
            startLogging();
        } else if (Intent.ACTION_SEND.equals(a)) {
            Uri u = i.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class);
            if (u != null) tagShared(List.of(u));
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(a)) {
            ArrayList<Uri> us = i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri.class);
            if (us != null && !us.isEmpty()) tagShared(us);
        }
    }

    // ---- logging -------------------------------------------------------------------------------

    private void toggleLogging() {
        if (Prefs.logging(this)) {
            LocationService.stop(this);
            refresh();
        } else {
            startLogging();
        }
    }

    private void startLogging() {
        if (!LocationService.hasLocationPermission(this)) {
            requestPermissions(new String[]{
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                    Manifest.permission.POST_NOTIFICATIONS}, REQ_PERM_START);
            return;
        }
        LocationService.start(this);
        refresh();
    }

    private void setMode(int mode) {
        if (Prefs.mode(this) == mode) return;
        Prefs.setMode(this, mode);
        if (Prefs.logging(this)) LocationService.start(this); // re-requests with the new settings
        LocationService.refreshTile(this);
        refresh();
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] results) {
        if (req == REQ_PERM_START) {
            if (LocationService.hasLocationPermission(this)) {
                LocationService.start(this);
            } else {
                append(getString(R.string.need_fine_location));
            }
        }
        refresh();
    }

    // ---- tagging -------------------------------------------------------------------------------

    private void tagShared(List<Uri> uris) {
        saveTagSettings();
        append(getString(R.string.tagging_shared, uris.size()));
        bg.execute(() -> {
            Tagger t = new Tagger(this);
            for (Uri u : uris) {
                String line = t.process(u, true);
                runOnUiThread(() -> append(line));
            }
            runOnUiThread(() -> append(getString(R.string.tag_summary, t.tagged, t.skipped)));
        });
    }

    private void tagFolder() {
        String f = Prefs.folder(this);
        if (f == null) {
            append(getString(R.string.pick_folder_first));
            return;
        }
        saveTagSettings();
        append(getString(R.string.tagging_folder));
        bg.execute(() -> {
            Tagger t = new Tagger(this);
            try {
                for (String line : t.processFolder(Uri.parse(f))) runOnUiThread(() -> append(line));
                runOnUiThread(() -> append(getString(R.string.tag_summary, t.tagged, t.skipped)));
            } catch (Exception e) {
                runOnUiThread(() -> append(getString(R.string.folder_unreadable, e.getMessage())));
            }
        });
    }

    private void saveTagSettings() {
        if (offset == null) return;
        Prefs.setOffsetMin(this, parseInt(offset, 0));
        Prefs.setMaxGapMin(this, Math.max(1, parseInt(maxGap, 30)));
        Prefs.setOverwrite(this, overwrite.isChecked());
    }

    private static int parseInt(EditText e, int def) {
        try {
            return Integer.parseInt(e.getText().toString().trim());
        } catch (NumberFormatException ex) {
            return def;
        }
    }

    // ---- retention -----------------------------------------------------------------------------

    /** Shortening the period deletes old points at once, so ask first when there are any. */
    private void changeRetention(int days, RadioGroup group) {
        int oldDays = Prefs.retentionDays(this);
        if (days == oldDays) return;
        long cutoff = days <= 0 ? -1 : System.currentTimeMillis() - days * 86_400_000L;
        bg.execute(() -> {
            int doomed = cutoff < 0 ? 0 : TrackDb.get(this).countBefore(cutoff);
            runOnUiThread(() -> {
                if (doomed == 0) {
                    Prefs.setRetentionDays(this, days);
                    refresh();
                    return;
                }
                new AlertDialog.Builder(this)
                        .setTitle(R.string.retention_title)
                        .setMessage(getString(R.string.retention_message, doomed))
                        .setPositiveButton(R.string.retention_ok, (d, w) -> {
                            Prefs.setRetentionDays(this, days);
                            bg.execute(() -> {
                                int n = TrackDb.get(this).deleteBefore(cutoff);
                                runOnUiThread(() -> {
                                    append(getString(R.string.deleted_old, n));
                                    refresh();
                                });
                            });
                        })
                        .setNegativeButton(R.string.cancel, (d, w) -> checkRetention(group, oldDays))
                        .setOnCancelListener(d -> checkRetention(group, oldDays))
                        .show();
            });
        });
    }

    private static void checkRetention(RadioGroup group, int days) {
        for (int i = 0; i < KEEP_DAYS.length; i++) {
            if (KEEP_DAYS[i] == days) ((RadioButton) group.getChildAt(i)).setChecked(true);
        }
    }

    private void confirmDeleteAll() {
        bg.execute(() -> {
            int n = TrackDb.get(this).count();
            runOnUiThread(() -> {
                if (n == 0) {
                    append(getString(R.string.nothing_to_delete));
                    return;
                }
                new AlertDialog.Builder(this)
                        .setTitle(R.string.delete_all_title)
                        .setMessage(getString(R.string.delete_all_message, n))
                        .setPositiveButton(R.string.delete_all_ok, (d, w) -> bg.execute(() -> {
                            int deleted = TrackDb.get(this).deleteAll();
                            runOnUiThread(() -> {
                                append(getString(R.string.deleted_all, deleted));
                                refresh();
                            });
                        }))
                        .setNeutralButton(R.string.gpx_export, (d, w) -> exportGpx())
                        .setNegativeButton(R.string.cancel, null)
                        .show();
            });
        });
    }

    // ---- documents -----------------------------------------------------------------------------

    private void pickFolder() {
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION), REQ_FOLDER);
    }

    private void exportGpx() {
        String name = "JustPutGPS-" + new SimpleDateFormat("yyyyMMdd", Locale.ROOT).format(new Date()) + ".gpx";
        startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/gpx+xml")
                .putExtra(Intent.EXTRA_TITLE, name), REQ_EXPORT);
    }

    private void importGpx() {
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*"), REQ_IMPORT);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        Uri u = data.getData();
        if (req == REQ_FOLDER) {
            getContentResolver().takePersistableUriPermission(u,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            Prefs.setFolder(this, u.toString());
            refresh();
        } else if (req == REQ_EXPORT) {
            bg.execute(() -> {
                try (OutputStream out = getContentResolver().openOutputStream(u)) {
                    List<TrackDb.Point> pts = TrackDb.get(this).all();
                    Gpx.write(out, pts);
                    runOnUiThread(() -> append(getString(R.string.gpx_exported, pts.size())));
                } catch (Exception e) {
                    runOnUiThread(() -> append(getString(R.string.gpx_export_failed, e.getMessage())));
                }
            });
        } else if (req == REQ_IMPORT) {
            bg.execute(() -> {
                try (InputStream in = getContentResolver().openInputStream(u)) {
                    List<TrackDb.Point> pts = Gpx.read(in);
                    int added = TrackDb.get(this).insert(pts, "gpx");
                    runOnUiThread(() -> {
                        append(getString(R.string.gpx_imported, added, pts.size()));
                        refresh();
                    });
                } catch (Exception e) {
                    runOnUiThread(() -> append(getString(R.string.gpx_import_failed, e.getMessage())));
                }
            });
        }
    }

    // ---- UI ------------------------------------------------------------------------------------

    private void refresh() {
        boolean on = Prefs.logging(this);
        toggle.setText(on ? R.string.logging_stop : R.string.logging_start);
        (Prefs.mode(this) == Prefs.MODE_GPS ? gps : balanced).setChecked(true);
        boolean bgOk = checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        background.setVisibility(bgOk ? View.GONE : View.VISIBLE);
        permission.setText(bgOk ? R.string.perm_always : R.string.perm_while_in_use);

        String f = Prefs.folder(this);
        folder.setText(f == null ? getString(R.string.folder_none) : getString(R.string.folder_label, folderLabel(Uri.parse(f))));

        bg.execute(() -> {
            String line = LocationService.statusLine(this);
            TrackDb db = TrackDb.get(this);
            int total = db.count();
            TrackDb.Point oldest = total == 0 ? null : db.after(Long.MIN_VALUE);
            String info = oldest == null ? getString(R.string.track_none)
                    : getString(R.string.track_info, total,
                            DateFormat.getDateInstance(DateFormat.MEDIUM).format(new Date(oldest.time)),
                            Math.max(1, total * 60 / 1024));
            runOnUiThread(() -> {
                status.setText((on ? getString(R.string.status_on, Prefs.modeLabel(this)) : getString(R.string.status_off)) + "\n" + line);
                trackInfo.setText(info);
            });
        });
    }

    private static String folderLabel(Uri tree) {
        try {
            String id = android.provider.DocumentsContract.getTreeDocumentId(tree);
            int colon = id.indexOf(':');
            return colon >= 0 ? id.substring(colon + 1) : id;
        } catch (Exception e) {
            return tree.toString();
        }
    }

    private void append(String line) {
        log.append(line + "\n");
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    private void buildUi() {
        int pad = dp(16);
        scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root);

        // Logging
        TextView first = header(getString(R.string.section_logging));
        first.setPadding(0, 0, 0, dp(6));
        root.addView(first);
        status = text("", 15);
        root.addView(status);
        RadioGroup modes = new RadioGroup(this);
        balanced = new RadioButton(this);
        balanced.setText(R.string.mode_balanced_desc);
        gps = new RadioButton(this);
        gps.setText(R.string.mode_gps_desc);
        modes.addView(balanced);
        modes.addView(gps);
        balanced.setOnClickListener(v -> setMode(Prefs.MODE_BALANCED));
        gps.setOnClickListener(v -> setMode(Prefs.MODE_GPS));
        root.addView(modes);
        toggle = button(getString(R.string.logging_start), v -> toggleLogging());
        root.addView(toggle);
        permission = text("", 13);
        root.addView(permission);
        background = button(getString(R.string.perm_always_button), v -> requestPermissions(
                new String[]{Manifest.permission.ACCESS_BACKGROUND_LOCATION}, REQ_PERM_BACKGROUND));
        root.addView(background);

        // Tagging
        root.addView(header(getString(R.string.section_tagging)));
        root.addView(text(getString(R.string.tagging_help), 13));
        folder = text("", 14);
        root.addView(folder);
        LinearLayout row = new LinearLayout(this);
        row.addView(button(getString(R.string.choose_folder), v -> pickFolder()), weight());
        row.addView(button(getString(R.string.process_folder), v -> tagFolder()), weight());
        root.addView(row);
        root.addView(text(getString(R.string.offset_label), 13));
        offset = number(Prefs.offsetMin(this), true);
        root.addView(offset);
        root.addView(text(getString(R.string.max_gap_label), 13));
        maxGap = number(Prefs.maxGapMin(this), false);
        root.addView(maxGap);
        overwrite = new CheckBox(this);
        overwrite.setText(R.string.overwrite_label);
        overwrite.setChecked(Prefs.overwrite(this));
        root.addView(overwrite);

        // Track
        root.addView(header(getString(R.string.section_track)));
        trackInfo = text("", 14);
        root.addView(trackInfo);
        root.addView(text(getString(R.string.retention_label), 13));
        RadioGroup keep = new RadioGroup(this);
        keep.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < KEEP_DAYS.length; i++) {
            RadioButton r = new RadioButton(this);
            r.setText(KEEP_LABELS[i]);
            r.setChecked(Prefs.retentionDays(this) == KEEP_DAYS[i]);
            int days = KEEP_DAYS[i];
            r.setOnClickListener(v -> changeRetention(days, keep));
            keep.addView(r);
        }
        root.addView(keep);
        LinearLayout row2 = new LinearLayout(this);
        row2.addView(button(getString(R.string.gpx_export), v -> exportGpx()), weight());
        row2.addView(button(getString(R.string.gpx_import), v -> importGpx()), weight());
        root.addView(row2);
        root.addView(button(getString(R.string.delete_all_title), v -> confirmDeleteAll()));

        root.addView(header(getString(R.string.section_updates)));
        CheckBox updates = new CheckBox(this);
        updates.setText(R.string.update_check);
        updates.setChecked(Prefs.updateCheck(this));
        updates.setOnCheckedChangeListener((b, on) -> {
            Prefs.setUpdateCheck(this, on);
            UpdateCheck.schedule(this);
            if (on && Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_PERM_NOTIFY);
            }
        });
        root.addView(updates);
        root.addView(text(getString(R.string.update_check_help), 13));

        root.addView(header(getString(R.string.section_log)));
        log = text("", 12);
        log.setTypeface(Typeface.MONOSPACE);
        log.setTextIsSelectable(true);
        root.addView(log);

        setContentView(scroll);
    }

    private TextView header(String s) {
        TextView t = text(s, 17);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(20), 0, dp(6));
        return t;
    }

    private TextView text(String s, int sp) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setPadding(0, dp(2), 0, dp(2));
        return t;
    }

    private Button button(String s, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        return b;
    }

    private EditText number(int value, boolean signed) {
        EditText e = new EditText(this);
        e.setInputType(InputType.TYPE_CLASS_NUMBER | (signed ? InputType.TYPE_NUMBER_FLAG_SIGNED : 0));
        e.setText(Integer.toString(value));
        return e;
    }

    private static LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
