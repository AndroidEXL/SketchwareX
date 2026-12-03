package pro.sketchware.activities.main.fragments.projects_store;

import android.content.Intent;
import android.content.Context;
import android.os.Environment;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.animation.LinearInterpolator;
import android.widget.LinearLayout;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import androidx.appcompat.app.AlertDialog;
import com.hcaptcha.sdk.HCaptcha;
import com.hcaptcha.sdk.HCaptchaConfig;
import com.hcaptcha.sdk.HCaptchaSize;
import org.json.JSONObject;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import pro.sketchware.BuildConfig;
import pro.sketchware.utility.Network;
import pro.sketchware.utility.FileUtil;
import org.jetbrains.annotations.NotNull;
import java.io.File;
import java.util.List;
import dev.pranav.filepicker.FilePickerCallback;
import dev.pranav.filepicker.FilePickerDialogFragment;
import dev.pranav.filepicker.FilePickerOptions;
import dev.pranav.filepicker.SelectionMode;
import mod.hey.studios.project.backup.BackupRestoreManager;

import androidx.core.widget.NestedScrollView;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.chip.Chip;
import com.google.gson.Gson;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;

import pro.sketchware.activities.main.fragments.projects_store.adapters.ProjectScreenshotsAdapter;
import pro.sketchware.activities.main.fragments.projects_store.api.ProjectModel;
import pro.sketchware.databinding.FragmentStoreProjectPreviewBinding;
import pro.sketchware.utility.SketchwareUtil;
import pro.sketchware.utility.UI;
import mod.hey.studios.util.Helper;
import pro.sketchware.R;

public class ProjectPreviewActivity extends BaseAppCompatActivity {
    private static final long TITLE_CONTAINER_FADE_DURATION = 150L;

    private FragmentStoreProjectPreviewBinding binding;
    private ProjectModel.Project project;
    private boolean isTitleContainerShown;
    private HCaptcha captcha;
    private AlertDialog progress;
    private boolean downloadInProgress;
    private final ExecutorService downloadExecutor = Executors.newSingleThreadExecutor();
    private static final String SITE_KEY = "1556b5da-8736-4724-80b2-f57a6ade43a6";
    private static final String GUEST_ENDPOINT = "https://sketchub.in/api/v2/download_project_guest.php";

    @Override
    public void onCreate(Bundle savedInstanceState) {
        enableEdgeToEdgeNoContrast();
        super.onCreate(savedInstanceState);

        binding = FragmentStoreProjectPreviewBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        loadProjectData(getIntent().getExtras());
    }

    private void loadProjectData(Bundle bundle) {
        if (bundle == null) return;

        String json = bundle.getString("project_json");
        try { project = new Gson().fromJson(json, ProjectModel.Project.class); }
        catch (RuntimeException e) { finish(); return; }
        if (project == null || project.getId() == null || !project.getId().matches("[0-9]+")) { finish(); return; }

        binding.name.setText(project.getTitle());
        binding.author.setText(project.getUserName());
        binding.description.setText(project.getDescription());

        String whatIsNew = project.getWhatsnew();
        if (whatIsNew == null || whatIsNew.isEmpty()) {
            binding.cardWhatIsNew.setVisibility(View.GONE);
        } else {
            binding.cardWhatIsNew.setVisibility(View.VISIBLE);
            binding.whatIsNew.setText(whatIsNew);
        }

        if ("1".equals(project.getIsEditorChoice())) {
            addChip(Helper.getResString(R.string.msg_editor_s_choice));
        }

        if ("1".equals(project.getIsVerified())) {
            addChip(Helper.getResString(R.string.project_preview_verified));
        }

        addChip(project.getCategory());

        binding.downloads.setText(Helper.getResString(R.string.project_preview_downloads_value, project.getDownloads()));
        binding.filesize.setText(Helper.getResString(R.string.project_preview_size_value, project.getProjectSize()));
        try {
            binding.timestamp.setText(Helper.getResString(R.string.project_preview_released_value, DateFormat.getDateInstance().format(new Date(Long.parseLong(project.getPublishedTimestamp())))));
        } catch (Exception ignored) { binding.timestamp.setVisibility(View.GONE); }
        binding.btnComments.setOnClickListener(v -> openCommentsSheet());
        binding.btnDownload.setOnClickListener(v -> beginDownload());
        binding.btnOpenIn.setOnClickListener(v -> openProject());
        binding.btnBack.setOnClickListener(v -> finish());

        binding.toolbarTitle.setSelected(true);
        binding.toolbarTitle.setText(project.getTitle());
        binding.toolbarSubtitle.setText(project.getUserName());

        ArrayList<String> screenshots = new ArrayList<>();
        for (int i = 0; i <= 4; i++) {
            String screenshot = getScreenshot(i);
            if (screenshot != null && !screenshot.isEmpty()) {
                screenshots.add(screenshot);
            }
        }

        binding.screenshots.setAdapter(new ProjectScreenshotsAdapter(screenshots));

        UI.loadImageFromUrl(binding.icon, project.getIcon());
        UI.addSystemWindowInsetToPadding(binding.content, true, true, true, true);
        UI.addSystemWindowInsetToMargin(binding.buttonsContainer, true, false, true, true);
        UI.addSystemWindowInsetToPadding(binding.topScrim, false, true, false, false);
        UI.addSystemWindowInsetToPadding(binding.toolbar, true, true, true, false);

        binding.scrollView.setOnScrollChangeListener((NestedScrollView.OnScrollChangeListener) (v, v1, v2, v3, v4) -> {
            int[] location = new int[2];
            binding.author.getLocationOnScreen(location);

            if (location[1] + binding.author.getHeight() + UI.getStatusBarHeight(this) < binding.toolbar.getHeight()) {
                if (isTitleContainerShown) return;
                isTitleContainerShown = true;

                binding.toolbarTitleContainer.setVisibility(View.VISIBLE);
                binding.toolbarTitleContainer.setTranslationY(24f);

                binding.topScrim.animate().alpha(1f).setDuration(TITLE_CONTAINER_FADE_DURATION).start();
                binding.toolbarTitleContainer.animate()
                        .alpha(1f)
                        .translationY(0f)
                        .setInterpolator(new LinearInterpolator())
                        .setDuration(TITLE_CONTAINER_FADE_DURATION)
                        .start();
            } else {
                if (!isTitleContainerShown) return;
                isTitleContainerShown = false;

                binding.topScrim.animate().alpha(0f).setDuration(TITLE_CONTAINER_FADE_DURATION).start();
                binding.toolbarTitleContainer.animate()
                        .translationY(24f)
                        .alpha(0f)
                        .setInterpolator(new LinearInterpolator())
                        .setDuration(TITLE_CONTAINER_FADE_DURATION)
                        .start();
            }
        });
    }

    private void addChip(String name) {
        Chip chip = new Chip(binding.chipsContainer.getContext());
        chip.setText(name);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -1);
        params.setMarginEnd(SketchwareUtil.dpToPx(12f));
        binding.chipsContainer.addView(chip, params);
    }

    private void openCommentsSheet() {
        CommentsBottomSheet sheet = new CommentsBottomSheet();
        sheet.show(getSupportFragmentManager(), /* tag= */ CommentsBottomSheet.class.getSimpleName());
    }

    private String getScreenshot(int index) {
        return switch (index) {
            case 0 -> project.getScreenshot1();
            case 1 -> project.getScreenshot2();
            case 2 -> project.getScreenshot3();
            case 3 -> project.getScreenshot4();
            case 4 -> project.getScreenshot5();
            default -> null;
        };
    }

    private void beginDownload() {
        if (downloadInProgress) return;
        String type = project.getProjectType();
        if (type != null && !"sketchware_project".equals(type) && !"sketchware_pro".equals(type)
                && !"sh_recovery".equals(type)) {
            new MaterialAlertDialogBuilder(this).setMessage(R.string.sketchub_unsupported_type)
                    .setPositiveButton(R.string.sketchub_open_download, (d, w) -> openProject())
                    .setNegativeButton(R.string.common_word_cancel, null).show();
            return;
        }
        String key = getSharedPreferences("sketchub", Context.MODE_PRIVATE)
                .getString("api_key", BuildConfig.SKETCHUB_API_KEY);
        if (key == null || key.trim().isEmpty() || "null".equals(key)) {
            SketchwareUtil.toastError(getString(R.string.sketchub_key_required));
            return;
        }
        String token = getSharedPreferences("sketchub", Context.MODE_PRIVATE).getString("guest_token", "");
        if (token == null || token.isEmpty()) solveCaptcha();
        else requestDownload("access_token", token, true);
    }

    private void solveCaptcha() {
        if (isFinishing() || isDestroyed()) return;
        try {
            if (captcha == null) {
                captcha = HCaptcha.getClient(this);
                captcha.addOnSuccessListener(response -> {
                    String token = response.getTokenResult();
                    response.markUsed();
                    if (token != null && !token.isEmpty()) requestDownload("hcaptcha_response", token, false);
                    else SketchwareUtil.toastError(getString(R.string.sketchub_captcha_failed));
                });
                captcha.addOnFailureListener(error -> {
                    if (!isFinishing() && !isDestroyed()) SketchwareUtil.toastError(getString(R.string.sketchub_captcha_failed));
                });
                captcha.setup(HCaptchaConfig.builder().siteKey(SITE_KEY).size(HCaptchaSize.NORMAL).build());
            }
            captcha.verifyWithHCaptcha();
        } catch (RuntimeException e) {
            SketchwareUtil.toastError(getString(R.string.sketchub_captcha_failed));
        }
    }

    private void requestDownload(String tokenType, String token, boolean retryCaptcha) {
        if (isFinishing() || isDestroyed() || downloadInProgress) return;
        downloadInProgress = true;
        progress = new MaterialAlertDialogBuilder(this).setMessage(R.string.sketchub_preparing_download)
                .setCancelable(false).create();
        progress.show();
        Map<String, String> body = new HashMap<>();
        body.put("api_key", getSharedPreferences("sketchub", Context.MODE_PRIVATE)
                .getString("api_key", BuildConfig.SKETCHUB_API_KEY));
        body.put("project_id", project.getId());
        body.put(tokenType, token);
        new Network().postForm(GUEST_ENDPOINT, null, body, response -> {
            if (isFinishing() || isDestroyed()) { dismissProgress(); return; }
            try {
                JSONObject result = new JSONObject(response == null ? "" : response);
                if (!"success".equalsIgnoreCase(result.optString("status"))) {
                    if (retryCaptcha && (result.optString("status_code").contains("TOKEN")
                            || result.optString("status_code").contains("CAPTCHA"))) {
                        getSharedPreferences("sketchub", Context.MODE_PRIVATE).edit().remove("guest_token").apply();
                        dismissProgress();
                        solveCaptcha();
                        return;
                    }
                    dismissProgress();
                    showDownloadFailure();
                    return;
                }
                String nextToken = result.optString("new_access_token", "");
                android.content.SharedPreferences.Editor prefs = getSharedPreferences("sketchub", Context.MODE_PRIVATE).edit();
                if (nextToken.isEmpty()) prefs.remove("guest_token"); else prefs.putString("guest_token", nextToken);
                prefs.apply();
                downloadArchive(result.optString("message", ""));
            } catch (Exception e) {
                dismissProgress();
                showDownloadFailure();
            }
        });
    }

    private void downloadArchive(String link) {
        downloadExecutor.execute(() -> {
            File archive = null;
            File backup = null;
            String failure = null;
            try {
                archive = SketchubDownload.download(link, getCacheDir());
                backup = SketchubDownload.findCompatibleBackup(archive, getCacheDir());
            } catch (IOException | RuntimeException error) {
                failure = error.getMessage();
            }
            boolean savedUnsupported = false;
            if (archive != null && backup == null && "Unsupported Sketchware project format".equals(failure)) {
                File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                File dest = new File(dir, "Sketchub-" + project.getId() + "-" + System.currentTimeMillis() + ".zip");
                try { FileUtil.copyDirectory(archive, dest); savedUnsupported = true; }
                catch (IOException error) { dest.delete(); }
            }
            File downloaded = archive;
            File compatible = backup;
            boolean saved = savedUnsupported;
            runOnUiThread(() -> {
                dismissProgress();
                if (isFinishing() || isDestroyed()) {
                    if (downloaded != null) downloaded.delete();
                    if (compatible != null && !compatible.equals(downloaded)) compatible.delete();
                    return;
                }
                if (compatible == null) {
                    if (downloaded != null) downloaded.delete();
                    if (saved) new MaterialAlertDialogBuilder(this).setMessage(R.string.sketchub_format_not_supported)
                            .setPositiveButton(android.R.string.ok, null).show();
                    else showDownloadFailure();
                    return;
                }
                new BackupRestoreManager(this).doRestore(compatible.getAbsolutePath(), false, () -> {
                    compatible.delete();
                    if (downloaded != null && !compatible.equals(downloaded)) downloaded.delete();
                });
            });
        });
    }

    private void dismissProgress() {
        downloadInProgress = false;
        if (progress != null) { progress.dismiss(); progress = null; }
    }

    private void showDownloadFailure() {
        if (isFinishing() || isDestroyed()) return;
        new MaterialAlertDialogBuilder(this).setMessage(R.string.sketchub_download_failed)
                .setPositiveButton(R.string.sketchub_open_download, (d, w) -> openProject())
                .setNeutralButton(R.string.sketchub_import_download, (d, w) -> pickDownloadedBackup())
                .setNegativeButton(R.string.common_word_cancel, null).show();
    }

    @Override protected void onDestroy() {
        if (captcha != null) { captcha.removeAllListeners(); captcha.destroy(); captcha = null; }
        dismissProgress();
        downloadExecutor.shutdown();
        super.onDestroy();
    }

    private void pickDownloadedBackup() {
        FilePickerOptions options = new FilePickerOptions();
        options.setSelectionMode(SelectionMode.FILE);
        options.setMultipleSelection(false);
        options.setExtensions(new String[]{"swb", "zip"});
        options.setTitle(getString(R.string.sketchub_import_download));
        FilePickerCallback callback = new FilePickerCallback() {
            @Override public void onFilesSelected(@NotNull List<? extends File> files) {
                if (files.isEmpty() || downloadInProgress) return;
                File selected = files.get(0);
                downloadInProgress = true;
                progress = new MaterialAlertDialogBuilder(ProjectPreviewActivity.this)
                        .setMessage(R.string.sketchub_preparing_download).setCancelable(false).create();
                progress.show();
                downloadExecutor.execute(() -> {
                    File found = null;
                    try { found = SketchubDownload.findCompatibleBackup(selected, getCacheDir()); }
                    catch (IOException ignored) { }
                    File backup = found;
                    runOnUiThread(() -> {
                        dismissProgress();
                        if (isFinishing() || isDestroyed()) {
                            if (backup != null && !backup.equals(selected)) backup.delete();
                            return;
                        }
                        if (backup == null) { showDownloadFailure(); return; }
                        new BackupRestoreManager(ProjectPreviewActivity.this)
                                .doRestore(backup.getAbsolutePath(), false, () -> {
                                    if (!backup.equals(selected)) backup.delete();
                                });
                    });
                });
            }
        };
        new FilePickerDialogFragment(options, callback).show(getSupportFragmentManager(), "sketchubBackupPicker");
    }

    private void openProject() {
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setData(Uri.parse("https://web.sketchub.in/p/" + project.getId()));
        startActivity(intent);
    }
}
