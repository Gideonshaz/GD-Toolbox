package com.gideon.gdtoolbox;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.core.content.FileProvider;

import java.io.File;

public class MainActivity extends Activity {

    // ---- fixed paths / matchers for this phone (Termux + Magisk) ----
    private static final String TERMUX_BASH = "/data/data/com.termux/files/usr/bin/bash";
    private static final String DC_MATCH   = "[d]esktop-commander/dist/index.js remote";
    private static final String MOCK_PKG   = "ru.gavrikov.mocklocations";

    private static final int REQ_PICK_AUDIO = 1001;

    private TextView status;
    private Button btnPtt, btnMock, btnMockSpot;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_main);
        status = findViewById(R.id.txtStatus);
        btnPtt = findViewById(R.id.btnPttToggle);
        btnMock = findViewById(R.id.btnMockToggle);
        btnMockSpot = findViewById(R.id.btnMockSpot);

        findViewById(R.id.btnAudioToVoice).setOnClickListener(v -> pickAudio());
        btnPtt.setOnClickListener(v -> togglePtt());
        findViewById(R.id.btnDcStart).setOnClickListener(v -> dcStart());
        findViewById(R.id.btnDcStop).setOnClickListener(v -> dcStop());
        btnMock.setOnClickListener(v -> toggleMock());
        btnMockSpot.setOnClickListener(v -> setMockSpot());

        refreshPttLabel();
        refreshSpotLabel();
        refreshMockLabel();
        if (!RootShell.hasRoot()) log("⚠ Root not granted yet — tap a root button and allow the su prompt.");
    }

    // ===== 1. Audio -> Voice Note =====
    private void pickAudio() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("audio/*");
        startActivityForResult(i, REQ_PICK_AUDIO);
    }

    @Override
    protected void onActivityResult(int req, int res, @Nullable Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_PICK_AUDIO && res == RESULT_OK && data != null && data.getData() != null) {
            final Uri src = data.getData();
            log("Converting… (16 kHz mono Opus)");
            new Thread(() -> {
                try {
                    File out = new File(getCacheDir(), "PTT-" + System.currentTimeMillis() + ".opus");
                    AudioConverter.convert(this, src, out);
                    runOnUiThread(() -> { log("✔ Converted: " + out.getName() + "\nOpening WhatsApp…"); shareToWhatsApp(out); });
                } catch (Exception e) {
                    runOnUiThread(() -> log("✘ Convert failed: " + e.getMessage()));
                }
            }).start();
        }
    }

    private void shareToWhatsApp(File opus) {
        try {
            // Flag the hook to treat the next shared audio as a PTT voice note
            if (Prefs.isPtt(this)) {
                RootShell.run("echo " + opus.getAbsolutePath() +
                        " > /data/local/tmp/gdtoolbox_ptt; chmod 644 /data/local/tmp/gdtoolbox_ptt");
            }
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".fp", opus);
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("audio/ogg");
            send.putExtra(Intent.EXTRA_STREAM, uri);
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            send.setPackage("com.whatsapp");
            startActivity(send);
        } catch (Exception e) {
            log("Share failed: " + e.getMessage() + "\nFile saved at: " + opus.getAbsolutePath());
        }
    }

    // ===== 2. Voice-note mode toggle =====
    private void togglePtt() {
        boolean now = !Prefs.isPtt(this);
        Prefs.setPtt(this, now);
        refreshPttLabel();
        log("Voice-note mode " + (now ? "ON — audio sends as a voice note" : "OFF — audio sends as a normal file"));
    }

    private void refreshPttLabel() {
        btnPtt.setText("🔁  Voice-note mode: " + (Prefs.isPtt(this) ? "ON" : "OFF"));
    }

    // ===== 3. Start Desktop Commander =====
    private void dcStart() {
        log("Starting Desktop Commander…");
        new Thread(() -> {
            String script =
                "IDX=$(ls $HOME/.npm/_npx/*/node_modules/@wonderwhy-er/desktop-commander/dist/index.js 2>/dev/null | head -1); " +
                "[ -z \"$IDX\" ] && { echo NO_DC; exit 1; }; " +
                "pgrep -f \"" + DC_MATCH + "\" >/dev/null && { echo ALREADY_RUNNING; exit 0; }; " +
                "mkdir -p $HOME/.claude-server-commander-logs; " +
                "setsid node \"$IDX\" remote >$HOME/.claude-server-commander-logs/gdtoolbox.log 2>&1 </dev/null & " +
                "echo STARTED";
            RootShell.Result r = RootShell.run(TERMUX_BASH + " -lc '" + script + "'");
            String msg;
            if (r.out.contains("STARTED")) msg = "✔ Desktop Commander started.";
            else if (r.out.contains("ALREADY_RUNNING")) msg = "• Already running.";
            else if (r.out.contains("NO_DC")) msg = "✘ DC install not found under ~/.npm/_npx.";
            else msg = "DC start output: " + r.out;
            runOnUiThread(() -> log(msg));
        }).start();
    }

    // ===== 4. Stop Desktop Commander =====
    private void dcStop() {
        log("Stopping Desktop Commander…");
        new Thread(() -> {
            RootShell.Result r = RootShell.run(TERMUX_BASH + " -lc 'pkill -f \"" + DC_MATCH +
                    "\" && echo STOPPED || echo NOT_RUNNING'");
            String msg = r.out.contains("STOPPED") ? "✔ Desktop Commander stopped."
                    : r.out.contains("NOT_RUNNING") ? "• It wasn't running."
                    : "DC stop output: " + r.out;
            runOnUiThread(() -> log(msg));
        }).start();
    }

    // ===== 5. Mock location toggle =====
    // GD Toolbox is now the mock GPS itself (MockGpsService), fed with the saved spot.
    private void toggleMock() {
        new Thread(() -> {
            final String me = getPackageName();
            if (MockGpsService.isRunning(this)) {
                stopService(new Intent(this, MockGpsService.class));
                RootShell.run("appops set " + me + " android:mock_location deny");
                runOnUiThread(() -> { refreshMockLabel(); log("📍 Mock location OFF — real GPS is back."); });
                return;
            }
            if (!Prefs.hasSpot(this)) {
                runOnUiThread(() -> { log("📌 No spot saved yet — set one first."); setMockSpot(); });
                return;
            }
            // runtime permissions + select GD Toolbox as the mock app, all via root
            RootShell.run("pm grant " + me + " android.permission.ACCESS_FINE_LOCATION; " +
                    "pm grant " + me + " android.permission.ACCESS_COARSE_LOCATION; " +
                    // no visible notification: with this permission off, Android 13 keeps the
                    // service running but never shows its notification
                    "pm revoke " + me + " android.permission.POST_NOTIFICATIONS");
            // make sure the old Fake GPS app isn't fighting us
            RootShell.run("appops set " + MOCK_PKG + " android:mock_location deny; am force-stop " + MOCK_PKG);
            RootShell.run("appops set " + me + " android:mock_location allow");
            Prefs.setMockError(this, "");
            try {
                startForegroundService(new Intent(this, MockGpsService.class));
                Thread.sleep(1500);
            } catch (Exception e) {
                Prefs.setMockError(this, "Could not start service: " + e.getMessage());
            }
            final boolean running = MockGpsService.isRunning(this);
            final String err = Prefs.getMockError(this);
            runOnUiThread(() -> {
                refreshMockLabel();
                if (running) log("📍 Mock location ON — sending " + spotText());
                else log("✘ Mock failed to start. " + err);
            });
        }).start();
    }

    private void refreshMockLabel() {
        final boolean on = MockGpsService.isRunning(this);
        btnMock.setText("📍  Mock location: " + (on ? "ON" : "OFF"));
    }

    private String spotText() {
        Double[] s = Prefs.getSpot(this);
        return s == null ? "not set" : String.format(java.util.Locale.US, "%.6f, %.6f", s[0], s[1]);
    }

    private void refreshSpotLabel() {
        btnMockSpot.setText("📌  Mock spot: " + spotText());
    }

    private void setMockSpot() {
        final EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_TEXT);
        et.setSingleLine(false);
        et.setHint("4.597500, 101.090100");
        Double[] cur = Prefs.getSpot(this);
        if (cur != null) et.setText(String.format(java.util.Locale.US, "%.6f, %.6f", cur[0], cur[1]));
        new AlertDialog.Builder(this)
                .setTitle("Mock spot")
                .setMessage("Paste latitude, longitude — or a full Google Maps link that contains the coordinates.")
                .setView(et)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save", (d, w) -> {
                    double[] p = MockGpsService.parseSpot(et.getText().toString());
                    if (p == null) {
                        Toast.makeText(this, "Couldn't read coordinates", Toast.LENGTH_LONG).show();
                        return;
                    }
                    Prefs.setSpot(this, p[0], p[1]);
                    refreshSpotLabel();
                    log("📌 Spot saved: " + spotText());
                    if (MockGpsService.isRunning(this)) {
                        // restart so the new spot takes effect immediately
                        stopService(new Intent(this, MockGpsService.class));
                        new android.os.Handler().postDelayed(() -> {
                            try { startForegroundService(new Intent(this, MockGpsService.class)); }
                            catch (Exception ignore) { }
                        }, 600);
                    }
                })
                .show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshMockLabel();
    }

    private void log(String s) {
        status.setText(s);
    }
}
