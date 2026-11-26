package io.github.dqot.justputgps;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.net.Uri;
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
    private static final int REQ_FOLDER = 10;
    private static final int REQ_EXPORT = 11;
    private static final int REQ_IMPORT = 12;

    private final ExecutorService bg = Executors.newSingleThreadExecutor();

    private static final int[] KEEP_DAYS = {90, 365, 0};
    private static final String[] KEEP_LABELS = {"3개월", "1년", "무제한"};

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
                append("정확한 위치 권한이 필요함. 대략적인 위치만 허용하면 수 km 오차가 생김");
            }
        }
        refresh();
    }

    // ---- tagging -------------------------------------------------------------------------------

    private void tagShared(List<Uri> uris) {
        saveTagSettings();
        append("공유받은 사진 " + uris.size() + "장 처리 중");
        bg.execute(() -> {
            Tagger t = new Tagger(this);
            for (Uri u : uris) {
                String line = t.process(u, true);
                runOnUiThread(() -> append(line));
            }
            runOnUiThread(() -> append("완료: " + t.tagged + "장 태그, " + t.skipped + "장 건너뜀"));
        });
    }

    private void tagFolder() {
        String f = Prefs.folder(this);
        if (f == null) {
            append("먼저 폴더를 선택");
            return;
        }
        saveTagSettings();
        append("폴더 처리 중");
        bg.execute(() -> {
            Tagger t = new Tagger(this);
            try {
                for (String line : t.processFolder(Uri.parse(f))) runOnUiThread(() -> append(line));
                runOnUiThread(() -> append("완료: " + t.tagged + "장 태그, " + t.skipped + "장 건너뜀"));
            } catch (Exception e) {
                runOnUiThread(() -> append("폴더를 읽을 수 없음: " + e.getMessage() + ". 폴더를 다시 선택"));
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
                        .setTitle("오래된 기록 삭제")
                        .setMessage("보관 기간을 줄이면 지난 기록 " + doomed + "개가 바로 삭제됨. 되돌릴 수 없음.")
                        .setPositiveButton("삭제하고 변경", (d, w) -> {
                            Prefs.setRetentionDays(this, days);
                            bg.execute(() -> {
                                int n = TrackDb.get(this).deleteBefore(cutoff);
                                runOnUiThread(() -> {
                                    append("지난 기록 " + n + "개 삭제");
                                    refresh();
                                });
                            });
                        })
                        .setNegativeButton("취소", (d, w) -> checkRetention(group, oldDays))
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
                    append("지울 기록 없음");
                    return;
                }
                new AlertDialog.Builder(this)
                        .setTitle("기록 전체 삭제")
                        .setMessage("위치 기록 " + n + "개를 모두 지움. 되돌릴 수 없음. "
                                + "필요하면 먼저 GPX로 내보내기.")
                        .setPositiveButton("전체 삭제", (d, w) -> bg.execute(() -> {
                            int deleted = TrackDb.get(this).deleteAll();
                            runOnUiThread(() -> {
                                append("기록 " + deleted + "개 삭제");
                                refresh();
                            });
                        }))
                        .setNeutralButton("GPX 내보내기", (d, w) -> exportGpx())
                        .setNegativeButton("취소", null)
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
                    runOnUiThread(() -> append("GPX 내보냄: " + pts.size() + "개 지점"));
                } catch (Exception e) {
                    runOnUiThread(() -> append("GPX 내보내기 실패: " + e.getMessage()));
                }
            });
        } else if (req == REQ_IMPORT) {
            bg.execute(() -> {
                try (InputStream in = getContentResolver().openInputStream(u)) {
                    List<TrackDb.Point> pts = Gpx.read(in);
                    int added = TrackDb.get(this).insert(pts, "gpx");
                    runOnUiThread(() -> {
                        append("GPX 가져옴: " + pts.size() + "개 중 " + added + "개 새로 추가");
                        refresh();
                    });
                } catch (Exception e) {
                    runOnUiThread(() -> append("GPX 가져오기 실패: " + e.getMessage()));
                }
            });
        }
    }

    // ---- UI ------------------------------------------------------------------------------------

    private void refresh() {
        boolean on = Prefs.logging(this);
        toggle.setText(on ? "기록 중지" : "기록 시작");
        (Prefs.mode(this) == Prefs.MODE_GPS ? gps : balanced).setChecked(true);
        boolean bgOk = checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        background.setVisibility(bgOk ? View.GONE : View.VISIBLE);
        permission.setText(bgOk
                ? "위치 권한: 항상 허용. 기록은 켰을 때만 함. 타일만으로 켜고 끌 수 있고, "
                        + "재부팅이나 앱 업데이트 뒤에도 켜져 있던 기록이 자동으로 다시 시작됨"
                : "위치 권한: 앱 사용 중에만 허용. 타일을 누르면 앱이 잠깐 열리면서 기록이 켜짐. "
                        + "재부팅이나 앱 업데이트 뒤에는 기록이 꺼진 채로 남음. "
                        + "'항상 허용'은 권한만 바꾸는 것이고, 기록은 여전히 켰을 때만 함");

        String f = Prefs.folder(this);
        folder.setText(f == null ? "폴더: 선택 안 함" : "폴더: " + folderLabel(Uri.parse(f)));

        bg.execute(() -> {
            String line = LocationService.statusLine(this);
            TrackDb db = TrackDb.get(this);
            int total = db.count();
            TrackDb.Point oldest = total == 0 ? null : db.after(Long.MIN_VALUE);
            String info = oldest == null ? "저장된 기록 없음"
                    : "저장된 기록 " + total + "개 · " + new SimpleDateFormat("yyyy.M.d", Locale.KOREA)
                            .format(oldest.time) + "부터 · 약 " + Math.max(1, total * 60 / 1024) + "KB";
            runOnUiThread(() -> {
                status.setText((on ? "● 기록 중 · " + Prefs.modeLabel(this) : "○ 꺼짐") + "\n" + line);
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
        TextView first = header("위치 기록");
        first.setPadding(0, 0, 0, dp(6));
        root.addView(first);
        status = text("", 15);
        root.addView(status);
        RadioGroup modes = new RadioGroup(this);
        balanced = new RadioButton(this);
        balanced.setText("균형 모드 (기본) · Wi-Fi와 기지국, 약 100m, 배터리 적게 씀");
        gps = new RadioButton(this);
        gps.setText("GPS 모드 · 수 m 정확도, 배터리 더 씀");
        modes.addView(balanced);
        modes.addView(gps);
        balanced.setOnClickListener(v -> setMode(Prefs.MODE_BALANCED));
        gps.setOnClickListener(v -> setMode(Prefs.MODE_GPS));
        root.addView(modes);
        toggle = button("기록 시작", v -> toggleLogging());
        root.addView(toggle);
        permission = text("", 13);
        root.addView(permission);
        background = button("위치 권한을 '항상 허용'으로 바꾸기", v -> requestPermissions(
                new String[]{Manifest.permission.ACCESS_BACKGROUND_LOCATION}, REQ_PERM_BACKGROUND));
        root.addView(background);

        // Tagging
        root.addView(header("사진에 위치 넣기"));
        root.addView(text("Lightroom에서 JPG로 내보낼 때 메타데이터 '모두', 위치 정보 포함으로 설정. "
                + "공유 메뉴에서 'JustPutGPS로 위치 넣기'를 고르거나, "
                + "Quick Share 받는 폴더(Download/Quick Share)를 선택해 한 번에 처리", 13));
        folder = text("", 14);
        root.addView(folder);
        LinearLayout row = new LinearLayout(this);
        row.addView(button("폴더 선택", v -> pickFolder()), weight());
        row.addView(button("폴더 처리", v -> tagFolder()), weight());
        root.addView(row);
        root.addView(text("시간 보정 (분, 카메라 시간에 더함. 시간대가 틀렸을 때 예: 60, -60)", 13));
        offset = number(Prefs.offsetMin(this), true);
        root.addView(offset);
        root.addView(text("최대 간격 (분, 이보다 먼 기록만 있으면 건너뜀)", 13));
        maxGap = number(Prefs.maxGapMin(this), false);
        root.addView(maxGap);
        overwrite = new CheckBox(this);
        overwrite.setText("이미 위치가 있는 사진도 덮어쓰기");
        overwrite.setChecked(Prefs.overwrite(this));
        root.addView(overwrite);

        // Track
        root.addView(header("기록 관리"));
        trackInfo = text("", 14);
        root.addView(trackInfo);
        root.addView(text("보관 기간 (지난 기록은 하루 한 번 자동 삭제)", 13));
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
        row2.addView(button("GPX 내보내기", v -> exportGpx()), weight());
        row2.addView(button("GPX 가져오기", v -> importGpx()), weight());
        root.addView(row2);
        root.addView(button("기록 전체 삭제", v -> confirmDeleteAll()));

        root.addView(header("로그"));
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
