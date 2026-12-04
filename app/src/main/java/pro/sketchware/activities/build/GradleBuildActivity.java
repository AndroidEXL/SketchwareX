package pro.sketchware.activities.build;

import android.annotation.SuppressLint;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Menu;
import android.view.MenuItem;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.widget.Toolbar;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.example.ubuntuterminal.MainActivity;
import com.example.ubuntuterminal.TerminalManager;
import com.example.ubuntuterminal.setup.Installer;
import com.google.android.material.appbar.MaterialToolbar;
import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalSessionClient;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import a.a.a.wq;
import mod.hey.studios.util.Helper;
import pro.sketchware.R;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Gradle build page driven by the vendored Ubuntu terminal. Prepares
 * /storage/emulated/0/.sketchware/mysc/&lt;sc_id&gt;-gradle (the base folder for the
 * build), installs JDK/Gradle/Android SDK inside the terminal on first run and
 * streams the whole build log live into this page.
 */
public class GradleBuildActivity extends BaseAppCompatActivity implements TerminalSessionClient {

    private final Handler handler = new Handler(Looper.getMainLooper());
    private String scId;
    private String gradleDir;
    private File attemptDir;
    private TerminalSession session;
    private TextView logText;
    private TextView statusText;
    private ScrollView logScroll;
    private boolean buildFinished;
    private boolean logUpdatePending;
    /** sc_ids with a live gradle session - prevents a second build from starting. */
    private static final java.util.Set<String> ACTIVE_BUILDS = new java.util.HashSet<>();

    @SuppressLint("SetTextI18n")
    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_gradle_build);

        scId = getIntent().getStringExtra("sc_id");
        if (scId == null || !scId.matches("[0-9]+")) {
            finish();
            return;
        }
        gradleDir = new File(new File(EnvironmentRoot(), ".sketchware/mysc"),
                scId + "-gradle").getAbsolutePath();

        MaterialToolbar toolbar = findViewById(R.id.topAppBar);
        toolbar.setSubtitle(scId + " · " + getString(R.string.gb_subtitle_gradle));
        toolbar.setNavigationOnClickListener(Helper.getBackPressedClickListener(this));
        toolbar.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == R.id.action_gb_exit) {
                exitGracefully();
                finish();
                return true;
            }
            return false;
        });

        logText = findViewById(R.id.logText);
        statusText = findViewById(R.id.statusText);
        logScroll = findViewById(R.id.logScroll);

        if (!Installer.Companion.isInstalled(this)) {
            // Terminal not ready: create the gradle path, then let the user
            // finish the terminal setup in the terminal page itself.
            new File(gradleDir).mkdirs();
            SketchwareUtil.toastError(getString(R.string.gb_not_ready));
            startActivity(new Intent(this, MainActivity.class));
            finish();
            return;
        }

        new File(gradleDir).mkdirs();
        appendLog("=== " + getString(R.string.gb_starting) + " ===");
        handler.postDelayed(this::startBuildSession, 300);
    }

    private static File EnvironmentRoot() {
        return android.os.Environment.getExternalStorageDirectory();
    }

    private void startBuildSession() {
        if (!ACTIVE_BUILDS.add(scId)) {
            // A gradle session for this project is still alive (orphaned from a
            // previous exit). Never start a second build on top of it.
            statusText.setText(R.string.gb_finished);
            appendLog("=== " + getString(R.string.gb_already_running) + " ===");
            buildFinished = true;
            return;
        }
        statusText.setText(R.string.gb_running);
        appendLog("=== Preparing project sources ===");
        new Thread(() -> {
            try {
                File attempts = new File(gradleDir, "attempts");
                if (!attempts.isDirectory() && !attempts.mkdirs()) throw new IOException("Cannot create attempts directory");
                attemptDir = BuildDirectoryTransaction.createAttempt(new File(attempts, "project"), "build");
                GitHubActionsBuildActivity.generateProject(getApplicationContext(), scId, attemptDir);
                prepareGeneratedGradleFiles(attemptDir);
                handler.post(this::startPreparedBuild);
            } catch (Exception e) {
                handler.post(() -> {
                    appendLog("prepare error: " + e.getMessage());
                    statusText.setText(R.string.gb_prepare_failed);
                    buildFinished = true;
                    ACTIVE_BUILDS.remove(scId);
                });
            }
        }).start();
    }

    private void startPreparedBuild() {
        if (isFinishing() || isDestroyed()) {
            ACTIVE_BUILDS.remove(scId);
            return;
        }
        if (!writeBuildScript()) {
            statusText.setText(R.string.gb_prepare_failed);
            buildFinished = true;
            ACTIVE_BUILDS.remove(scId);
            return;
        }

        appendLog("$ bash /sdcard/.sketchware/mysc/" + scId + "-gradle/build.sh");
        statusText.setText(R.string.gb_running);

        session = TerminalManager.INSTANCE.createSession(getApplicationContext(), this).getSession();
        /* A TerminalView normally drives the session: only its updateSize() call
         * creates the emulator AND spawns the shell process. This page has no
         * terminal view, so initialize the emulator explicitly (80x24 grid) -
         * without it the pty never starts and the log stays empty. */
        session.updateSize(80, 24);
        handler.postDelayed(() -> {
            if (session != null && session.isRunning()) {
                String command = "bash /sdcard/.sketchware/mysc/" + scId
                        + "-gradle/build.sh; rc=$?; echo \"[SKETCHWARE_BUILD_EXITED $rc]\"; exit \"$rc\"\n";
                byte[] data = command.getBytes(StandardCharsets.UTF_8);
                session.write(data, 0, data.length);
            }
        }, 1200);
    }

    /** AGP expects namespace on the android block and no package on the manifest. */
    private void prepareGeneratedGradleFiles(File root) throws IOException {
        File module = new File(root, "app/build.gradle");
        String gradle = readFile(module);
        java.util.regex.Matcher namespace = java.util.regex.Pattern.compile(
                "(?m)^\\s*namespace\\s+([\"'][^\"']+[\"'])\\s*$").matcher(gradle);
        if (!namespace.find()) throw new IOException("Generated Gradle namespace is missing");
        String value = namespace.group(1);
        gradle = namespace.replaceFirst("");
        gradle = gradle.replaceFirst("android\\s*\\{", "android {\n    namespace " + value);
        writeFile(module, gradle);
        File manifest = new File(root, "app/src/main/AndroidManifest.xml");
        String xml = readFile(manifest).replaceFirst(
                "(?s)(<manifest\\b[^>]*?)\\s+package\\s*=\\s*\"[^\"]*\"", "$1");
        writeFile(manifest, xml);
    }

    private boolean writeBuildScript() {
        try (java.io.InputStream in = getAssets().open("devtools/gradle-local.sh");
             java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
            String script = new String(out.toByteArray(), StandardCharsets.UTF_8)
                    .replace("@@SC_ID@@", scId)
                    .replace("@@ATTEMPT@@", attemptDir.getName());
            writeFile(new File(gradleDir, "build.sh"), script);
            return true;
        } catch (IOException e) {
            appendLog("script error: " + e.getMessage());
            return false;
        }
    }

    // ---------------------------------------------------------------- log helpers

    private void appendLog(String line) {
        String current = logText.getText().toString();
        if (current.length() > 24000) {
            current = current.substring(current.length() - 12000);
        }
        logText.setText(current + line + "\n");
        logScroll.post(() -> logScroll.fullScroll(android.view.View.FOCUS_DOWN));
    }

    private void refreshTranscript() {
        if (session == null || session.getEmulator() == null
                || session.getEmulator().getScreen() == null) {
            return;
        }
        String text = session.getEmulator().getScreen().getTranscriptText();
        if (text == null) return;
        if (text.length() > 24000) {
            text = text.substring(text.length() - 20000);
        }
        logText.setText(text);
        logScroll.post(() -> logScroll.fullScroll(android.view.View.FOCUS_DOWN));
    }

    private static String readFile(File file) throws IOException {
        try (java.io.FileInputStream in = new java.io.FileInputStream(file);
             java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) != -1) {
                out.write(buffer, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static void writeFile(File file, String content) throws IOException {
        File parent = file.getParentFile();
        if (parent != null) parent.mkdirs();
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static void copyDir(File source, File target) {
        if (source == null || !source.isDirectory()) return;
        File[] children = source.listFiles();
        if (children == null) return;
        target.mkdirs();
        for (File child : children) {
            File dest = new File(target, child.getName());
            if (child.isDirectory()) {
                copyDir(child, dest);
            } else {
                try (java.io.FileInputStream in = new java.io.FileInputStream(child);
                     java.io.FileOutputStream out = new java.io.FileOutputStream(dest)) {
                    byte[] buffer = new byte[8192];
                    int n;
                    while ((n = in.read(buffer)) != -1) {
                        out.write(buffer, 0, n);
                    }
                } catch (IOException ignored) {
                }
            }
        }
    }

    // ---------------------------------------------------------------- TerminalSessionClient

    @Override
    public void onTextChanged(TerminalSession changedSession) {
        // called on the main thread; throttle redraws a little
        if (!logUpdatePending) {
            logUpdatePending = true;
            handler.postDelayed(() -> {
                logUpdatePending = false;
                refreshTranscript();
            }, 250);
        }
    }

    @Override
    public void onTitleChanged(TerminalSession changedSession) {
    }

    @Override
    public void onSessionFinished(TerminalSession finishedSession) {
        buildFinished = true;
        ACTIVE_BUILDS.remove(scId);
        refreshTranscript();
        String transcript = logText.getText().toString();
        java.util.regex.Matcher result = java.util.regex.Pattern
                .compile("\\[SKETCHWARE_BUILD_EXITED ([0-9]+)\\]").matcher(transcript);
        String code = null;
        while (result.find()) code = result.group(1);
        if ("0".equals(code)) {
            statusText.setText(R.string.gb_build_succeeded);
        } else {
            statusText.setText(R.string.gb_build_failed);
        }
    }

    @Override
    public void onCopyTextToClipboard(TerminalSession session, String text) {
    }

    @Override
    public void onPasteTextFromClipboard(TerminalSession session) {
    }

    @Override
    public void onBell(TerminalSession session) {
    }

    @Override
    public void onColorsChanged(TerminalSession session) {
    }

    @Override
    public void onTerminalCursorStateChange(boolean state) {
    }

    @Override
    public Integer getTerminalCursorStyle() {
        return com.termux.terminal.TerminalEmulator.DEFAULT_TERMINAL_CURSOR_STYLE;
    }

    @Override
    public void logError(String tag, String message) {
        appendLog("[error] " + message);
    }

    @Override
    public void logWarn(String tag, String message) {
    }

    @Override
    public void logInfo(String tag, String message) {
    }

    @Override
    public void logDebug(String tag, String message) {
    }

    @Override
    public void logVerbose(String tag, String message) {
    }

    @Override
    public void logStackTraceWithMessage(String tag, String message, Exception e) {
        appendLog("[error] " + message);
    }

    @Override
    public void logStackTrace(String tag, Exception e) {
    }

    private void exitGracefully() {
        // Ctrl-C interrupts the foreground command (gradle/java/curl) directly -
        // SIGKILL on the shell alone would orphan it and it would keep running
        // (and eating memory) in the background after the page is gone.
        if (session != null && session.isRunning() && !buildFinished) {
            session.write("\u0003");
            handler.postDelayed(() -> {
                if (session != null) {
                    session.finishIfRunning();
                }
            }, 700);
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        // never let pending posts (delayed build start / command write) fire
        // against a destroyed page or a dead session
        handler.removeCallbacksAndMessages(null);
        if (session != null && !buildFinished) {
            session.finishIfRunning();
        }
        ACTIVE_BUILDS.remove(scId);
    }
}
