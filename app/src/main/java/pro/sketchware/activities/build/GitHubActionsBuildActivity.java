package pro.sketchware.activities.build;

import android.annotation.SuppressLint;
import android.content.Intent;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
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
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import a.a.a.ProjectBuilder;
import a.a.a.eC;
import a.a.a.hC;
import a.a.a.iC;
import a.a.a.kC;
import a.a.a.lC;
import a.a.a.wq;
import a.a.a.yB;
import a.a.a.yq;
import mod.hey.studios.util.Helper;
import pro.sketchware.R;
import pro.sketchware.activities.github.GitHubApiClient;
import pro.sketchware.activities.github.GitHubSession;
import pro.sketchware.utility.FilePathUtil;
import pro.sketchware.utility.FileUtil;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Uploads the whole project to GitHub, triggers an Android build workflow and
 * streams the Actions run log live into this page.
 */
public class GitHubActionsBuildActivity extends BaseAppCompatActivity {

    private static final long MAX_FILE_SIZE = 25_000_000L;
    private static final int MAX_FILES = 1000;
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

            // 1) generate a buildable Android/Gradle project from the design data
            // (the raw project dir only contains Sketchware's own binary formats)
            post(() -> setStatus(getString(R.string.ga_converting)));
            File convertedRoot = convertProject();
            post(() -> setStatus(getString(R.string.ga_uploading)));

            // 2) ensure the build repository exists
            final String fullName = ensureBuildRepo(token, login, repoName);

            // 3) upload the project files in one commit
            List<GitHubApiClient.TreeEntry> entries = collectProjectFiles(convertedRoot, fullName);
            if (entries.isEmpty()) {
                post(() -> appendLog("WARNING: no generated project files found in "
                        + convertedRoot));
            } else {
                GitHubApiClient.commitTreeChanges(token, fullName, "main", entries,
                        "Upload project " + scId + " from device");
                post(() -> appendLog("Uploaded " + entries.size()
                        + " files in one commit"));
            }

            // 4) ensure the build workflow exists (push triggers it)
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

            // 5) watch the run live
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
                            ? "BUILD DONE (downloading the APK…)"
                            : "BUILD FAILED (" + conclusion + ")") + " ===");
                    SketchwareUtil.toast(finalText);
                });
                if (ok) {
                    downloadApk(token, fullName, runId);
                }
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

    /** Downloads the run's "apk" artifact (a zip), extracts the APK into
     * /sdcard/Download and opens the system installer. */
    private void downloadApk(String token, String fullName, long runId) {
        try {
            JsonArray artifacts = GitHubApiClient.listRunArtifacts(token, fullName, runId);
            String archiveUrl = null;
            for (JsonElement element : artifacts) {
                JsonObject artifact = element.getAsJsonObject();
                if ("apk".equals(artifact.get("name").getAsString())
                        && artifact.has("archive_download_url")) {
                    archiveUrl = artifact.get("archive_download_url").getAsString();
                    break;
                }
            }
            if (archiveUrl == null) {
                post(() -> appendLog("WARNING: no apk artifact found"));
                return;
            }
            post(() -> setStatus(getString(R.string.ga_downloading)));
            File zip = new File(getCacheDir(), "sketchware-apk-" + java.util.UUID.randomUUID() + ".zip");
            GitHubApiClient.downloadRawFile(token, archiveUrl, zip);

            File downloadDir = new File("/sdcard/Download");
            if (!downloadDir.isDirectory() && !downloadDir.mkdirs()) {
                downloadDir = getExternalFilesDir(null);
            }
            if (downloadDir == null) throw new IOException("No download directory available");
            String uniqueName = "SketchwarePro-" + scId + "-" + runId + "-" + java.util.UUID.randomUUID();
            File target = new File(downloadDir, uniqueName + ".apk");
            File partial = new File(downloadDir, uniqueName + ".partial");
            try (java.util.zip.ZipInputStream zin = new java.util.zip.ZipInputStream(
                    new java.io.BufferedInputStream(new java.io.FileInputStream(zip)))) {
                java.util.zip.ZipEntry entry;
                boolean found = false;
                byte[] buffer = new byte[16384];
                while ((entry = zin.getNextEntry()) != null) {
                    if (entry.isDirectory() || !entry.getName().endsWith(".apk")) {
                        continue;
                    }
                    try (java.io.OutputStream out = new java.io.FileOutputStream(partial)) {
                        int n;
                        while ((n = zin.read(buffer)) != -1) {
                            out.write(buffer, 0, n);
                        }
                    }
                    found = true;
                    break;
                }
                if (!found) {
                    post(() -> appendLog("WARNING: artifact zip contains no APK"));
                    return;
                }
            }
            if (!partial.renameTo(target)) throw new IOException("Could not finalize downloaded APK");
            zip.delete();
            post(() -> {
                appendLog("=== APK saved to " + target.getAbsolutePath() + " ===");
                setStatus(getString(R.string.ga_apk_saved, target.getName()));
                SketchwareUtil.toast(getString(R.string.ga_apk_saved, target.getAbsolutePath()));
                installApk(target);
            });
            showApkAnalysis(target);
        } catch (Exception e) {
            post(() -> appendLog("=== APK download failed: " + e.getMessage() + " ==="));
        }
    }

    /** Bottom sheet listing the APK's biggest entries plus total sizes. */
    private void showApkAnalysis(File apk) {
        try (java.util.zip.ZipFile zipFile = new java.util.zip.ZipFile(apk)) {
            java.util.Enumeration<? extends java.util.zip.ZipEntry> en =
                    zipFile.entries();
            List<long[]> sizes = new ArrayList<>(); // [compressed, index]
            List<String> names = new ArrayList<>();
            long totalCompressed = 0;
            long totalUncompressed = 0;
            int index = 0;
            while (en.hasMoreElements()) {
                java.util.zip.ZipEntry entry = en.nextElement();
                if (entry.isDirectory()) continue;
                sizes.add(new long[]{entry.getCompressedSize(), index});
                names.add(entry.getName());
                totalCompressed += entry.getCompressedSize();
                totalUncompressed += entry.getSize();
                index++;
            }
            long finalUncompressed = totalUncompressed;
            int count = sizes.size();
            sizes.sort((a, b) -> Long.compare(b[0], a[0]));
            StringBuilder sb = new StringBuilder();
            sb.append(getString(R.string.ga_analyze_summary,
                    String.valueOf(count), formatSize(totalCompressed),
                    formatSize(finalUncompressed))).append("\n\n");
            int top = Math.min(25, sizes.size());
            for (int i = 0; i < top; i++) {
                long compressed = sizes.get(i)[0];
                String name = names.get((int) sizes.get(i)[1]);
                sb.append(formatSize(compressed)).append("  ·  ")
                        .append(name).append("\n");
            }
            String report = sb.toString();
            post(() -> {
                com.google.android.material.bottomsheet.BottomSheetDialog sheet =
                        new com.google.android.material.bottomsheet.BottomSheetDialog(this);
                android.widget.LinearLayout content =
                        new android.widget.LinearLayout(this);
                content.setOrientation(android.widget.LinearLayout.VERTICAL);
                int pad = dp(16);
                content.setPadding(pad, pad, pad, pad);
                content.setBackground(new com.google.android.material.shape.MaterialShapeDrawable(
                        com.google.android.material.shape.ShapeAppearanceModel.builder()
                                .setTopLeftCornerSize(dp(20))
                                .setTopRightCornerSize(dp(20))
                                .build()));
                content.getBackground().setTint(
                        pro.sketchware.utility.ThemeUtils.getColor(this, R.attr.colorSurface));
                android.widget.TextView title = new android.widget.TextView(this);
                title.setText(getString(R.string.ga_analyze_title));
                title.setTextSize(16f);
                title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                title.setTextColor(pro.sketchware.utility.ThemeUtils.getColor(this, R.attr.colorOnSurface));
                content.addView(title);
                android.widget.TextView body = new android.widget.TextView(this);
                body.setText(report);
                body.setTypeface(android.graphics.Typeface.MONOSPACE);
                body.setTextSize(12f);
                body.setTextColor(pro.sketchware.utility.ThemeUtils.getColor(this, R.attr.colorOnSurfaceVariant));
                android.widget.ScrollView scroll = new android.widget.ScrollView(this);
                scroll.addView(body);
                content.addView(scroll, new android.widget.LinearLayout.LayoutParams(
                        android.widget.LinearLayout.LayoutParams.MATCH_PARENT, dp(320)));
                sheet.setContentView(content);
                sheet.show();
            });
        } catch (Exception e) {
            post(() -> appendLog("APK analyze failed: " + e.getMessage()));
        }
    }

    private String formatSize(long bytes) {
        if (bytes >= 1024 * 1024) {
            return String.format("%.1f MB", bytes / 1024f / 1024f);
        }
        return String.format("%.0f KB", bytes / 1024f);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    /** Opens the system package installer for the downloaded APK. */
    private void installApk(File apk) {
        try {
            android.net.Uri uri = androidx.core.content.FileProvider.getUriForFile(this,
                    getPackageName() + ".provider", apk);
            Intent install = new Intent(Intent.ACTION_VIEW);
            install.setDataAndType(uri, "application/vnd.android.package-archive");
            install.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(install);
        } catch (Exception e) {
            post(() -> appendLog("Open the APK from /sdcard/Download to install ("
                    + e.getMessage() + ")"));
        }
    }

    // ---------------------------------------------------------------- project upload

    private List<GitHubApiClient.TreeEntry> collectProjectFiles(File rootFolder,
                                                                String fullName) {
        List<GitHubApiClient.TreeEntry> entries = new ArrayList<>();
        walk(rootFolder, rootFolder, entries, fullName);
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
                // The converted gradle project contains only build-relevant files,
                // so everything under the conversion root gets uploaded.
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

    // -------------------------------------------------------------- conversion

    /**
     * Runs the same source-export pipeline as the "Export source code" feature
     * and returns the generated, buildable Android/Gradle project root
     * (.sketchware/data/&lt;sc_id&gt;). Upstream of this, the raw project dir
     * (.sketchware/mysc/&lt;sc_id&gt;) only holds Sketchware's private formats,
     * which a remote CI could never compile.
     */
    private File convertProject() throws Exception {
        // Generate in a separate attempt: a failure must not erase the old build.
        File attempt = BuildDirectoryTransaction.createAttempt(new File(wq.d(scId)), "actions");
        return generateProject(getApplicationContext(), scId, attempt);
    }

    static File generateProject(Context context, String scId, File attempt) throws Exception {
        HashMap<String, Object> scMetadata = lC.b(scId);
        yq projectMetadata = new yq(context, attempt.getAbsolutePath(), scMetadata);

        hC hCVar = new hC(scId);
        kC kCVar = new kC(scId);
        eC eCVar = new eC(scId);
        iC iCVar = new iC(scId);
        hCVar.i();
        kCVar.s();
        eCVar.g();
        eCVar.e();
        iCVar.i();

        /* Extract project type template */
        projectMetadata.a(context, wq.e("600"));

        /* Start generating project files */
        ProjectBuilder builder = new ProjectBuilder(context, projectMetadata);
        projectMetadata.a(iCVar, hCVar, eCVar, yq.ExportType.ANDROID_STUDIO);
        builder.buildBuiltInLibraryInformation();
        projectMetadata.b(hCVar, eCVar, iCVar, builder.getBuiltInLibraryManager());

        if (yB.a(lC.b(scId), "custom_icon")) {
            projectMetadata.aa(wq.e() + File.separator + scId + File.separator + "mipmaps");
            if (yB.a(lC.b(scId), "isIconAdaptive", false)) {
                projectMetadata.createLauncherIconXml("""
                        <?xml version="1.0" encoding="utf-8" ?>
                        <adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android" >
                        <background android:drawable="@mipmap/ic_launcher_background"/>
                        <foreground android:drawable="@mipmap/ic_launcher_foreground"/>
                        <monochrome android:drawable="@mipmap/ic_launcher_monochrome"/>
                        </adaptive-icon>""");
            } else {
                projectMetadata.a(wq.e() + File.separator + scId + File.separator + "icon.png");
            }
        }
        projectMetadata.a();
        kCVar.b(projectMetadata.resDirectoryPath + File.separator + "drawable-xhdpi");
        kCVar.c(projectMetadata.resDirectoryPath + File.separator + "raw");
        kCVar.a(projectMetadata.assetsPath + File.separator + "fonts");
        projectMetadata.f();

        /* It makes no sense that those methods aren't static */
        FilePathUtil util = new FilePathUtil();
        File pathJava = new File(util.getPathJava(scId));
        File pathResources = new File(util.getPathResource(scId));
        File pathAssets = new File(util.getPathAssets(scId));
        File pathNativeLibraries = new File(util.getPathNativelibs(scId));

        if (pathJava.exists()) {
            FileUtil.copyDirectory(pathJava, new File(
                    projectMetadata.javaFilesPath + File.separator
                            + projectMetadata.packageNameAsFolders));
        }
        if (pathResources.exists()) {
            FileUtil.copyDirectory(pathResources, new File(projectMetadata.resDirectoryPath));
        }
        deduplicateValuesStyles(new File(projectMetadata.resDirectoryPath));
        String pathProguard = util.getPathProguard(scId);
        if (FileUtil.isExistFile(pathProguard)) {
            FileUtil.copyFile(pathProguard, projectMetadata.proguardFilePath);
        }
        if (pathAssets.exists()) {
            FileUtil.copyDirectory(pathAssets, new File(projectMetadata.assetsPath));
        }
        if (pathNativeLibraries.exists()) {
            FileUtil.copyDirectory(pathNativeLibraries,
                    new File(projectMetadata.generatedFilesPath, "jniLibs"));
        }

        File root = new File(projectMetadata.projectMyscPath);
        if (!new File(root, "app/build.gradle").isFile()) {
            throw new IOException("Gradle project generation produced no app/build.gradle");
        }
        return root;
    }

    /**
     * Gradle merges every values/*.xml into one table and rejects a style declared
     * in more than one file, so declarations of the same name are merged into one
     * style while keeping the higher-precedence item values. Copied from
     * ExportProjectActivity so an exported-style resource merge stays consistent.
     */
    private static void deduplicateValuesStyles(File resDirectory) {
        File[] entries = resDirectory.listFiles();
        if (entries == null) return;

        try {
            var documentBuilder = DocumentBuilderFactory.newInstance().newDocumentBuilder();
            Set<File> changed = new HashSet<>();
            Map<File, Document> documents = new HashMap<>();

            /* Only files in the same qualifier directory conflict with each other: values-night/
             * is a separate overlay and may legitimately redefine the same style. */
            for (File valueDir : entries) {
                if (!valueDir.isDirectory() || !valueDir.getName().startsWith("values")) continue;
                File[] xmlFiles = valueDir.listFiles((dir, name) -> name.endsWith(".xml"));
                if (xmlFiles == null) continue;

                Map<String, List<StyleDeclaration>> byName = new HashMap<>();
                for (File xmlFile : xmlFiles) {
                    Document document = documentBuilder.parse(xmlFile);
                    documents.put(xmlFile, document);
                    NodeList styles = document.getElementsByTagName("style");
                    for (int i = 0; i < styles.getLength(); i++) {
                        Element style = (Element) styles.item(i);
                        String name = style.getAttribute("name");
                        if (!name.isEmpty()) {
                            byName.computeIfAbsent(name, key -> new ArrayList<>())
                                    .add(new StyleDeclaration(xmlFile, style));
                        }
                    }
                }

                for (List<StyleDeclaration> declarations : byName.values()) {
                    if (declarations.size() < 2) continue;
                    /* Merge in descending precedence so imported items always replace generated
                     * ones, regardless of the order the files were read from disk. */
                    declarations.sort((a, b) -> {
                        int priority = Integer.compare(stylePriority(b.file), stylePriority(a.file));
                        if (priority != 0) return priority;
                        int items = Integer.compare(b.itemCount(), a.itemCount());
                        if (items != 0) return items;
                        return b.file.getName().compareTo(a.file.getName());
                    });
                    StyleDeclaration winner = declarations.get(0);
                    for (int i = 1; i < declarations.size(); i++) {
                        StyleDeclaration declaration = declarations.get(i);
                        mergeStyleItems(winner.element, declaration.element);
                        declaration.element.getParentNode().removeChild(declaration.element);
                        changed.add(declaration.file);
                    }
                    changed.add(winner.file);
                }
            }

            if (!changed.isEmpty()) {
                Transformer transformer = TransformerFactory.newInstance().newTransformer();
                transformer.setOutputProperty(OutputKeys.INDENT, "yes");
                for (File file : changed) {
                    transformer.transform(new DOMSource(documents.get(file)),
                            new StreamResult(file));
                }
            }
        } catch (Exception e) {
            Log.e("GitHubActionsBuild", "Could not deduplicate values styles", e);
        }
    }

    /** Generated styles live in styles.xml; imported styles in other value files override them. */
    private static int stylePriority(File file) {
        return file.getName().equals("styles.xml") ? 0 : 1;
    }

    private static void mergeStyleItems(Element winner, Element other) {
        /* An imported partial style may omit parent; keep the inherited parent from the
         * generated declaration. An explicit parent, including parent="", stays untouched. */
        if (!winner.hasAttribute("parent") && other.hasAttribute("parent")) {
            winner.setAttribute("parent", other.getAttribute("parent"));
        }
        NodeList items = other.getElementsByTagName("item");
        for (int i = 0; i < items.getLength(); i++) {
            Element item = (Element) items.item(i);
            String name = item.getAttribute("name");
            if (name.isEmpty() || hasItem(winner, name)) continue;
            winner.appendChild(winner.getOwnerDocument().importNode(item, true));
        }
    }

    private static boolean hasItem(Element style, String name) {
        NodeList children = style.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i) instanceof Element child
                    && child.getTagName().equals("item")
                    && name.equals(child.getAttribute("name"))) {
                return true;
            }
        }
        return false;
    }

    private static class StyleDeclaration {
        final File file;
        final Element element;

        StyleDeclaration(File file, Element element) {
            this.file = file;
            this.element = element;
        }

        int itemCount() {
            return element.getElementsByTagName("item").getLength();
        }
    }

    // ---------------------------------------------------------------- workflow

    private String buildWorkflowYaml() {
        return String.join("\n",
            "name: Android Build",
            "on: [push, workflow_dispatch]",
            "jobs:",
            "  build:",
            "    runs-on: ubuntu-latest",
            "    steps:",
            "      - uses: actions/checkout@v4",
            "      - uses: actions/setup-java@v4",
            "        with:",
            "          distribution: temurin",
            "          java-version: '17'",
            "      - name: Accept Android SDK licenses",
            "        run: yes | \"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager\" --licenses > /dev/null || true",
            "      - name: Build with Gradle",
            "        run: |",
            "          if [ ! -f build.gradle ] && [ ! -f build.gradle.kts ]; then",
            "            mkdir -p app/src/main",
            "            if [ -d resources ]; then cp -r resources/. app/src/main/res; else mkdir -p app/src/main/res; fi",
            "            [ -d assets ] && cp -r assets/. app/src/main/assets || true",
            "            [ -d fonts ] && (mkdir -p app/src/main/assets/fonts && cp -r fonts/. app/src/main/assets/fonts) || true",
            "            PKG=\"com.sketchware.build\"",
            "            if [ -f bin/AndroidManifest.xml ]; then",
            "              PKG=$(sed -n 's/.*package=\"\\([^\"]*\\)\".*/\\1/p' bin/AndroidManifest.xml | head -1)",
            "              [ -n \"$PKG\" ] || PKG=\"com.sketchware.build\"",
            "              cp bin/AndroidManifest.xml app/src/main/AndroidManifest.xml",
            "              sed -i 's/ package=\"[^\"]*\"//' app/src/main/AndroidManifest.xml || true",
            "            fi",
            "            HAS_JAVA=0",
            "            if [ -d bin/java ]; then",
            "              mkdir -p app/src/main/java && cp -r bin/java/. app/src/main/java/ && HAS_JAVA=1",
            "            fi",
            "            if [ ! -f app/src/main/AndroidManifest.xml ]; then",
            "              if [ \"$HAS_JAVA\" = \"0\" ]; then",
            "                mkdir -p \"app/src/main/java/$(printf '%s' \"$PKG\" | tr '.' '/')\"",
            "                printf 'package %s;\\n\\nimport android.app.Activity;\\nimport android.os.Bundle;\\n\\npublic class MainActivity extends Activity {\\n    @Override\\n    protected void onCreate(Bundle savedInstanceState) {\\n        super.onCreate(savedInstanceState);\\n    }\\n}\\n' \"$PKG\" > \"app/src/main/java/$(printf '%s' \"$PKG\" | tr '.' '/')/MainActivity.java\"",
            "                printf '<?xml version=\"1.0\" encoding=\"utf-8\"?>\\n<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\">\\n  <application android:label=\"Sketchware App\">\\n    <activity android:name=\".MainActivity\" android:exported=\"true\">\\n      <intent-filter>\\n        <action android:name=\"android.intent.action.MAIN\"/>\\n        <category android:name=\"android.intent.category.LAUNCHER\"/>\\n      </intent-filter>\\n    </activity>\\n  </application>\\n</manifest>\\n' > app/src/main/AndroidManifest.xml",
            "              else",
            "                printf '<?xml version=\"1.0\" encoding=\"utf-8\"?>\\n<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\">\\n  <application android:label=\"Sketchware App\"/>\\n</manifest>\\n' > app/src/main/AndroidManifest.xml",
            "              fi",
            "            fi",
            "            printf 'pluginManagement {\\n  repositories {\\n    google()\\n    mavenCentral()\\n    gradlePluginPortal()\\n  }\\n}\\ndependencyResolutionManagement {\\n  repositories {\\n    google()\\n    mavenCentral()\\n  }\\n}\\nrootProject.name = \"SketchwareBuild\"\\ninclude \":app\"\\n' > settings.gradle",
            "            printf 'plugins { id \"com.android.application\" version \"9.5.3\" apply false }\\n' > build.gradle",
            "            printf 'android.useAndroidX=true\\norg.gradle.jvmargs=-Xmx2048m\\n' > gradle.properties",
            "            printf 'plugins { id \"com.android.application\" }\\n' > app/build.gradle",
            "            printf 'android {\\n' >> app/build.gradle",
            "            printf '    namespace \"%s\"\\n' \"$PKG\" >> app/build.gradle",
            "            printf '    compileSdk 36\\n' >> app/build.gradle",
            "            printf '    defaultConfig {\\n' >> app/build.gradle",
            "            printf '        applicationId \"%s\"\\n' \"$PKG\" >> app/build.gradle",
            "            printf '        minSdk 26\\n' >> app/build.gradle",
            "            printf '        targetSdk 34\\n' >> app/build.gradle",
            "            printf '        versionCode 1\\n' >> app/build.gradle",
            "            printf '        versionName \"1.0\"\\n' >> app/build.gradle",
            "            printf '    }\\n' >> app/build.gradle",
            "            printf '}\\n' >> app/build.gradle",
            "          fi",
            "          GR=\"$PWD\"",
            "          if [ ! -x \"$GR/gradle-9.9.3/bin/gradle\" ]; then",
            "            curl -fL -o gradle.zip https://services.gradle.org/distributions/gradle-9.9.3-bin.zip && unzip -oq gradle.zip && rm -f gradle.zip",
            "          fi",
            "          \"$GR/gradle-9.9.3/bin/gradle\" -p \"$GR\" assembleDebug --no-daemon",
            "      - uses: actions/upload-artifact@v4",
            "        with:",
            "          name: apk",
            "          path: '**/build/outputs/apk/**/*.apk'",
            "");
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
