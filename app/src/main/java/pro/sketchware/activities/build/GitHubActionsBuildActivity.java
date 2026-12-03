package pro.sketchware.activities.build;

import android.annotation.SuppressLint;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.widget.Toolbar;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import a.a.a.wq;
import mod.hey.studios.util.Helper;
import pro.sketchware.R;
import pro.sketchware.activities.github.GitHubApiClient;
import pro.sketchware.activities.github.GitHubSession;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Uploads the whole project to GitHub, triggers an Android build workflow and
 * streams the Actions run log live into this page.
 */
public class GitHubActionsBuildActivity extends BaseAppCompatActivity {

    private static final long MAX_FILE_SIZE = 1_500_000L;
    private static final int MAX_FILES = 300;
    private static final long POLL_MILLIS = 6000L;
    private static final long TIMEOUT_MILLIS = 30 * 60 * 1000L;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final AtomicBoolean watching = new AtomicBoolean(false);

    private String scId;
    private String projectDir;
    private TextView logText;
    private TextView statusText;
    private ScrollView logScroll;

    @SuppressLint("SetTextI18n")
    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_github_actions);

        scId = getIntent().getStringExtra("sc_id");
        if (scId == null || scId.isEmpty()) {
            finish();
            return;
        }
        projectDir = wq.b(scId);

        MaterialToolbar toolbar = findViewById(R.id.topAppBar);
        toolbar.setSubtitle(scId);
        toolbar.setNavigationOnClickListener(Helper.getBackPressedClickListener(this));
        toolbar.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == R.id.action_ga_stop) {
                watching.set(false);
                SketchwareUtil.toast(getString(R.string.ga_stopped));
                return true;
            }
            return false;
        });

        logText = findViewById(R.id.logText);
        statusText = findViewById(R.id.statusText);
        logScroll = findViewById(R.id.logScroll);

        if (!GitHubSession.hasToken(this)) {
            SketchwareUtil.toastError(getString(R.string.ga_need_login));
            startActivity(new Intent(this, pro.sketchware.activities.github.GitHubAuthActivity.class));
            finish();
            return;
        }

        watching.set(true);
        executor.execute(this::uploadAndBuild);
    }

    private void appendLog(String line) {
        String current = logText.getText().toString();
        if (current.length() > 24000) {
            current = current.substring(current.length() - 12000);
        }
        logText.setText(current + line + "\n");
        logScroll.post(() -> logScroll.fullScroll(android.view.View.FOCUS_DOWN));
    }

    private void setStatus(String text) {
        statusText.setText(text);
    }

    // ---------------------------------------------------------------- build pipeline

    private void uploadAndBuild() {
        try {
            String token = GitHubSession.getToken(this);
            String login = GitHubSession.getUserLogin(this);
            String repoName = "SketchwarePro-" + scId;

            post(() -> setStatus(getString(R.string.ga_uploading)));

            // 1) ensure the build repository exists
            final String fullName = ensureBuildRepo(token, login, repoName);

            // 2) upload the project files in one commit
            List<GitHubApiClient.TreeEntry> entries = collectProjectFiles(fullName);
            if (entries.isEmpty()) {
                post(() -> appendLog("WARNING: no project files found in " + projectDir));
            } else {
                GitHubApiClient.commitTreeChanges(token, fullName, "main", entries,
                        "Upload project " + scId + " from device");
                post(() -> appendLog("Uploaded " + entries.size()
                        + " files in one commit"));
            }

            // 3) ensure the build workflow exists (push triggers it)
            post(() -> setStatus(getString(R.string.ga_workflow)));
            String[] existing = null;
            try {
                existing = GitHubApiClient.getFileContent(token, fullName,
                        ".github/workflows/android-build.yml", "main");
            } catch (Exception missing) {
                // new workflow file
            }
            try {
                GitHubApiClient.putFileContent(token, fullName,
                        ".github/workflows/android-build.yml",
                        buildWorkflowYaml(), "Add Android build workflow", "main",
                        existing == null ? null : existing[1]);
                post(() -> appendLog("Build workflow is in place - the push starts the run"));
            } catch (Exception workflowError) {
                if (existing != null) {
                    // an older workflow already triggers on push - keep going with it
                    post(() -> appendLog("WARNING: workflow update rejected, using the existing workflow"));
                } else {
                    throw new IOException(getString(
                            R.string.ga_workflow_scope_error, workflowError.getMessage()), workflowError);
                }
            }

            // 4) watch the run live
            watchRun(token, fullName);
        } catch (Exception e) {
            post(() -> {
                setStatus(getString(R.string.ga_upload_failed, e.getMessage()));
                appendLog("=== ERROR: " + e.getMessage() + " ===");
            });
        }
    }

    /** Creates the private build repository, or finds the existing one. */
    private String ensureBuildRepo(String token, String login, String repoName) throws Exception {
        try {
            JsonObject created = GitHubApiClient.createRepo(token, repoName,
                    "Sketchware Pro project " + scId, true, true);
            String name = created.get("full_name").getAsString();
            post(() -> appendLog("Created repository: " + name));
            return name;
        } catch (Exception exists) {
            String name = login + "/" + repoName;
            GitHubApiClient.getRepo(token, name);
            post(() -> appendLog("Using existing repository: " + name));
            return name;
        }
    }

    private void watchRun(String token, String fullName) throws Exception {
        post(() -> setStatus(getString(R.string.ga_waiting)));
        long deadline = System.currentTimeMillis() + TIMEOUT_MILLIS;
        long lastRunId = -1;
        boolean loggedRunning = false;

        while (System.currentTimeMillis() < deadline && watching.get()) {
            Thread.sleep(POLL_MILLIS);
            JsonArray runs = GitHubApiClient.listWorkflowRuns(token, fullName);
            if (runs.size() == 0) {
                continue;
            }
            JsonObject run = runs.get(0).getAsJsonObject();
            long runId = run.get("id").getAsLong();
            String status = run.has("status") ? run.get("status").getAsString() : "";
            String conclusion = run.has("conclusion") && !run.get("conclusion").isJsonNull()
                    ? run.get("conclusion").getAsString() : "";

            if ("completed".equals(status)) {
                // make sure the run we found is from our push (not an old one)
                if (lastRunId == -1 || runId != lastRunId) {
                    // an old completed run may still be newest until ours registers
                    if (isOldRun(run)) {
                        continue;
                    }
                }
                watching.set(false);
                boolean ok = "success".equals(conclusion);
                String finalText = ok ? getString(R.string.ga_success)
                        : getString(R.string.ga_failed);
                post(() -> {
                    setStatus(finalText);
                    appendLog("=== " + ("success".equals(conclusion)
                            ? "BUILD DONE (APK is in the run artifacts)"
                            : "BUILD FAILED (" + conclusion + ")") + " ===");
                    SketchwareUtil.toast(finalText);
                });
                return;
            }

            if ("in_progress".equals(status) || "queued".equals(status)) {
                if (runId != lastRunId) {
                    lastRunId = runId;
                    loggedRunning = false;
                    post(() -> appendLog("Run started: "
                            + (run.has("html_url") && !run.get("html_url").isJsonNull()
                            ? run.get("html_url").getAsString() : String.valueOf(runId))));
                }
                if (!loggedRunning) {
                    loggedRunning = true;
                    post(() -> setStatus(getString(R.string.ga_running)));
                }
                fetchLiveLogs(token, fullName, runId);
            }
        }
        post(() -> appendLog("=== Stopped watching (timeout or user) ==="));
    }

    /** Only trust a completed run whose started time is after this activity began. */
    private long startedAtMillis = System.currentTimeMillis();

    private boolean isOldRun(JsonObject run) {
        try {
            String created = run.get("created_at").getAsString();
            java.time.Instant instant = java.time.Instant.parse(created);
            return instant.toEpochMilli() < startedAtMillis;
        } catch (Exception e) {
            return false;
        }
    }

    private void fetchLiveLogs(String token, String fullName, long runId) {
        try {
            JsonArray jobs = GitHubApiClient.getWorkflowJobs(token, fullName, runId);
            for (JsonElement element : jobs) {
                JsonObject job = element.getAsJsonObject();
                long jobId = job.get("id").getAsLong();
                String jobStatus = job.has("status") ? job.get("status").getAsString() : "";
                if ("completed".equals(jobStatus)) {
                    continue;
                }
                String logs = GitHubApiClient.downloadText(token,
                        "https://api.github.com/repos/" + fullName
                                + "/actions/jobs/" + jobId + "/logs");
                String tail = logs;
                if (tail.length() > 20000) {
                    tail = tail.substring(tail.length() - 20000);
                }
                String finalTail = tail;
                post(() -> {
                    logText.setText(finalTail);
                    logScroll.post(() -> logScroll.fullScroll(android.view.View.FOCUS_DOWN));
                });
                return; // first live job is enough
            }
        } catch (Exception e) {
            // logs may not exist yet while steps run; ignore quietly
        }
    }

    // ---------------------------------------------------------------- project upload

    private List<GitHubApiClient.TreeEntry> collectProjectFiles(String fullName) {
        List<GitHubApiClient.TreeEntry> entries = new ArrayList<>();
        File root = new File(projectDir);
        walk(root, root, entries, fullName);
        return entries;
    }

    private void walk(File rootFolder, File current, List<GitHubApiClient.TreeEntry> entries,
                      String fullName) {
        File[] children = current.listFiles();
        if (children == null || entries.size() >= MAX_FILES) return;
        for (File child : children) {
            if (child.isDirectory()) {
                // skip regenerable build output
                if ("bin".equals(child.getName()) || "build".equals(child.getName())) {
                    continue;
                }
                walk(rootFolder, child, entries, fullName);
            } else {
                if (entries.size() >= MAX_FILES) return;
                if (child.length() > MAX_FILE_SIZE) {
                    post(() -> appendLog("skip (too big): "
                            + rootFolder.toPath().relativize(child.toPath())));
                    continue;
                }
                try {
                    // binary-safe: every file goes up as a base64 git blob
                    byte[] data = java.nio.file.Files.readAllBytes(child.toPath());
                    GitHubApiClient.TreeEntry entry = new GitHubApiClient.TreeEntry();
                    entry.path = rootFolder.toPath().relativize(child.toPath())
                            .toString().replace(File.separatorChar, '/');
                    entry.blobSha = GitHubApiClient.createBlob(GitHubSession.getToken(this),
                            fullName, data);
                    entries.add(entry);
                } catch (Exception e) {
                    post(() -> appendLog("skip (failed): " + child.getName()
                            + " - " + e.getMessage()));
                }
            }
        }
    }

    // ---------------------------------------------------------------- workflow

    private String buildWorkflowYaml() {
        return "name: Android Build\n"
                + "on: [push, workflow_dispatch]\n"
                + "jobs:\n"
                + "  build:\n"
                + "    runs-on: ubuntu-latest\n"
                + "    steps:\n"
                + "      - uses: actions/checkout@v4\n"
                + "      - uses: actions/setup-java@v4\n"
                + "        with:\n"
                + "          distribution: temurin\n"
                + "          java-version: '17'\n"
                + "      - name: Accept Android SDK licenses\n"
                + "        run: yes | \"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager\" --licenses || true\n"
                + "      - uses: gradle/actions/setup-gradle@v3\n"
                + "      - name: Scaffold gradle project if needed\n"
                + "        run: |\n"
                + "          if [ ! -f build.gradle ]; then\n"
                + "            mkdir -p app/src/main\n"
                + "            if [ -d resources ]; then cp -r resources/. app/src/main/res; else mkdir -p app/src/main/res; fi\n"
                + "            [ -d assets ] && cp -r assets/. app/src/main/assets || true\n"
                + "            [ -d fonts ] && (mkdir -p app/src/main/assets/fonts && cp -r fonts/. app/src/main/assets/fonts) || true\n"
                + "            [ -f bin/AndroidManifest.xml ] && cp bin/AndroidManifest.xml app/src/main/AndroidManifest.xml || true\n"
                + "            sed -i 's/ package=\"[^\"]*\"//' app/src/main/AndroidManifest.xml || true\n"
                + "            printf 'rootProject.name = \"SketchwareBuild\"\\ninclude \\\":app\\\"\\n' > settings.gradle\n"
                + "            printf 'plugins { id \"com.android.application\" version \"8.2.2\" apply false }\\n' > build.gradle\n"
                + "            printf 'android.useAndroidX=true\\norg.gradle.jvmargs=-Xmx2048m\\n' > gradle.properties\n"
                + "            printf 'plugins { id \"com.android.application\" }\\n' > app/build.gradle\n"
                + "            printf 'android {\\n' >> app/build.gradle\n"
                + "            printf '    namespace \"com.sketchware.build\"\\n' >> app/build.gradle\n"
                + "            printf '    compileSdk 34\\n' >> app/build.gradle\n"
                + "            printf '    defaultConfig {\\n' >> app/build.gradle\n"
                + "            printf '        applicationId \"com.sketchware.build\"\\n' >> app/build.gradle\n"
                + "            printf '        minSdk 26\\n' >> app/build.gradle\n"
                + "            printf '        targetSdk 34\\n' >> app/build.gradle\n"
                + "            printf '        versionCode 1\\n' >> app/build.gradle\n"
                + "            printf '        versionName \"1.0\"\\n' >> app/build.gradle\n"
                + "            printf '    }\\n' >> app/build.gradle\n"
                + "            printf '}\\n' >> app/build.gradle\n"
                + "          fi\n"
                + "      - run: gradle assembleDebug --no-daemon\n"
                + "      - uses: actions/upload-artifact@v4\n"
                + "        with:\n"
                + "          name: apk\n"
                + "          path: '**/build/outputs/apk/**/*.apk'\n";
    }

    private void post(Runnable runnable) {
        handler.post(runnable);
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        watching.set(false);
        executor.shutdownNow();
    }
}
