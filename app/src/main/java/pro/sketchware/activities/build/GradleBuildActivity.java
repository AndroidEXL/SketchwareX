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
    private String projectDir;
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
        if (scId == null || scId.isEmpty()) {
            finish();
            return;
        }
        projectDir = wq.b(scId);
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
        if (!prepareGradleProject()) {
            statusText.setText(R.string.gb_prepare_failed);
            appendLog("=== ERROR: could not prepare " + gradleDir + " ===");
            buildFinished = true;
            return;
        }
        writeBuildScript();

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
                        + "-gradle/build.sh; echo; echo '[SKETCHWARE_BUILD_EXITED '$?' ]'\n";
                byte[] data = command.getBytes(StandardCharsets.UTF_8);
                session.write(data, 0, data.length);
            }
        }, 1200);
    }

    /** Creates the gradle project skeleton under gradleDir when it is empty. */
    private boolean prepareGradleProject() {
        try {
            File root = new File(gradleDir);
            if (!root.exists() && !root.mkdirs()) {
                return false;
            }
            File appGradle = new File(root, "app/build.gradle");
            if (appGradle.exists()) {
                return true; // already scaffolded
            }
            File src = new File(projectDir);
            File resTarget = new File(root, "app/src/main/res");
            copyDir(new File(src, "resources"), resTarget);
            copyDir(new File(src, "assets"), new File(root, "app/src/main/assets"));
            File fonts = new File(src, "fonts");
            if (fonts.isDirectory()) {
                copyDir(fonts, new File(root, "app/src/main/assets/fonts"));
            }

            String manifest = "";
            File manifestFile = new File(src, "bin/AndroidManifest.xml");
            if (manifestFile.isFile()) {
                manifest = readFile(manifestFile);
            }
            String pkg = "com.sketchware." + scId;
            java.util.regex.Matcher matcher = java.util.regex.Pattern
                    .compile("package\\s*=\\s*\"([^\"]+)\"").matcher(manifest);
            if (matcher.find()) {
                pkg = matcher.group(1);
            }
            // AGP 8 forbids a package attribute in the manifest
            manifest = manifest.replaceFirst("\\s*package\\s*=\\s*\"[^\"]+\"", "");
            if (!manifest.isEmpty()) {
                writeFile(new File(root, "app/src/main/AndroidManifest.xml"), manifest);
            }

            writeFile(new File(root, "settings.gradle"),
                    "rootProject.name = \"Sketchware-" + scId + "\"\n"
                    + "include ':app'\n");
            writeFile(new File(root, "build.gradle"),
                    "plugins {\n"
                    + "    id 'com.android.application' version '8.2.2' apply false\n"
                    + "}\n");
            writeFile(new File(root, "gradle.properties"),
                    "android.useAndroidX=true\n"
                    + "org.gradle.jvmargs=-Xmx2048m\n");
            writeFile(new File(root, "app/build.gradle"),
                    "plugins {\n"
                    + "    id 'com.android.application'\n"
                    + "}\n"
                    + "android {\n"
                    + "    namespace '" + pkg + "'\n"
                    + "    compileSdk 34\n"
                    + "    defaultConfig {\n"
                    + "        applicationId '" + pkg + "'\n"
                    + "        minSdk 26\n"
                    + "        targetSdk 34\n"
                    + "        versionCode 1\n"
                    + "        versionName \"1.0\"\n"
                    + "    }\n"
                    + "    compileOptions {\n"
                    + "        sourceCompatibility JavaVersion.VERSION_17\n"
                    + "        targetCompatibility JavaVersion.VERSION_17\n"
                    + "    }\n"
                    + "}\n");
            return true;
        } catch (Exception e) {
            appendLog("prepare error: " + e.getMessage());
            return false;
        }
    }

    private void writeBuildScript() {
        StringBuilder s = new StringBuilder();
        s.append("#!/bin/bash\n");
        s.append("# Sketchware Gradle build script (generated)\n");
        s.append("set -o pipefail\n");
        s.append("GR=\"/sdcard/.sketchware/mysc/").append(scId).append("-gradle\"\n");
        s.append("cd \"$GR\" || { echo \"ERROR: cannot cd $GR\"; exit 1; }\n");
        s.append("export ANDROID_HOME=\"$GR/sdk\"\n");
        s.append("export ANDROID_SDK_ROOT=\"$ANDROID_HOME\"\n");
        s.append("echo \"=== [1/4] Preparing Java (JDK 17) ===\"\n");
        s.append("if ! command -v java >/dev/null 2>&1; then\n");
        s.append("  apt-get update -y && apt-get install -y openjdk-17-jdk-headless\n");
        s.append("fi\n");
        s.append("java -version || { echo \"ERROR: Java setup failed\"; exit 1; }\n");
        s.append("echo \"=== [2/4] Preparing Gradle 8.7 ===\"\n");
        s.append("if [ ! -x \"$GR/gradle-8.7/bin/gradle\" ]; then\n");
        s.append("  curl -fL -o gradle.zip https://services.gradle.org/distributions/gradle-8.7-bin.zip");
        s.append(" && unzip -oq gradle.zip && rm -f gradle.zip\n");
        s.append("fi\n");
        s.append("[ -x \"$GR/gradle-8.7/bin/gradle\" ] || { echo \"ERROR: Gradle download failed\"; exit 1; }\n");
        s.append("echo \"=== [3/4] Preparing Android SDK (platform 34 + build-tools) ===\"\n");
        s.append("if [ ! -d \"$GR/sdk/cmdline-tools\" ]; then\n");
        s.append("  mkdir -p \"$GR/sdk/cmdline-tools\"\n");
        s.append("  curl -fL -o sdk.zip https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip");
        s.append(" && unzip -oq sdk.zip -d \"$GR/sdk/cmdline-tools\" && rm -f sdk.zip\n");
        s.append("fi\n");
        s.append("SDKM=\"$(find \"$GR/sdk/cmdline-tools\" -name sdkmanager -type f | head -1)\"\n");
        s.append("[ -n \"$SDKM\" ] || { echo \"ERROR: SDK tools download failed\"; exit 1; }\n");
        s.append("yes | \"$SDKM\" --sdk_root=\"$ANDROID_HOME\" --licenses >/dev/null 2>&1\n");
        s.append("\"$SDKM\" --sdk_root=\"$ANDROID_HOME\" \"platforms;android-34\" \"build-tools;34.0.0\" \"platform-tools\"\n");
        s.append("echo \"=== [4/4] Gradle build (assembleDebug) ===\"\n");
        s.append("\"$GR/gradle-8.7/bin/gradle\" -p \"$GR\" assembleDebug --no-daemon\n");
        s.append("RC=$?\n");
        s.append("if [ $RC -eq 0 ]; then\n");
        s.append("  mkdir -p \"$GR/output\"\n");
        s.append("  find \"$GR/app/build/outputs\" -name \"*.apk\" -exec cp {} \"$GR/output/\" \\; 2>/dev/null\n");
        s.append("  echo \"=== BUILD DONE - APK copied to $GR/output ===\"\n");
        s.append("else\n");
        s.append("  echo \"=== BUILD FAILED (exit $RC) - check the log above ===\"\n");
        s.append("fi\n");
        try {
            File script = new File(gradleDir, "build.sh");
            writeFile(script, s.toString());
            script.setExecutable(true);
        } catch (Exception e) {
            appendLog("script error: " + e.getMessage());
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
        statusText.setText(R.string.gb_finished);
        SketchwareUtil.toast(getString(R.string.gb_finished));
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
