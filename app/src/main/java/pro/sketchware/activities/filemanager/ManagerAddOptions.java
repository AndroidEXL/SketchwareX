package pro.sketchware.activities.filemanager;

import android.view.View;
import android.widget.EditText;

import androidx.fragment.app.FragmentActivity;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import dev.pranav.filepicker.FilePickerCallback;
import dev.pranav.filepicker.FilePickerDialogFragment;
import dev.pranav.filepicker.FilePickerOptions;
import dev.pranav.filepicker.SelectionMode;
import pro.sketchware.R;
import pro.sketchware.databinding.BottomSheetFileManagerOptionsBinding;
import pro.sketchware.utility.FileUtil;
import pro.sketchware.utility.SketchwareUtil;

/** Common three-action sheet for project managers. */
public final class ManagerAddOptions {
    private ManagerAddOptions() {}

    public static void show(FragmentActivity activity, Runnable importFile,
                            Runnable importFolder, Runnable createFolder) {
        BottomSheetDialog dialog = new BottomSheetDialog(activity);
        BottomSheetFileManagerOptionsBinding binding = BottomSheetFileManagerOptionsBinding.inflate(activity.getLayoutInflater());
        binding.actionCreateFile.setVisibility(View.GONE);
        binding.actionImportFile.setOnClickListener(v -> { dialog.dismiss(); importFile.run(); });
        binding.actionImportFolder.setOnClickListener(v -> { dialog.dismiss(); importFolder.run(); });
        binding.actionCreateFolder.setOnClickListener(v -> { dialog.dismiss(); createFolder.run(); });
        dialog.setContentView(binding.getRoot());
        dialog.show();
    }

    public static void createFolder(FragmentActivity activity, File currentDir, Runnable refresh) {
        createFolder(activity, currentDir, folder -> refresh.run());
    }

    public static void createFolder(FragmentActivity activity, File currentDir, Consumer<File> onCreated) {
        EditText input = new EditText(activity);
        input.setSingleLine(true);
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.file_manager_create_folder)
                .setView(input)
                .setNegativeButton(R.string.common_word_cancel, null)
                .setPositiveButton(R.string.common_word_create, null)
                .create();
        dialog.setOnShowListener(ignored -> dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty() || name.equals(".") || name.equals("..") || name.contains("/") || name.contains("\\")) {
                        input.setError(activity.getString(R.string.manage_assets_invalid_name));
                        return;
                    }
                    File target = new File(currentDir, name);
                    if (target.exists()) {
                        input.setError(activity.getString(R.string.file_manager_file_already_exists));
                    } else if (!target.mkdir()) {
                        input.setError(activity.getString(R.string.manager_folder_create_failed));
                    } else {
                        dialog.dismiss();
                        onCreated.accept(target);
                    }
                }));
        dialog.show();
    }

    public static void importItems(FragmentActivity activity, File currentDir, SelectionMode mode, Runnable refresh) {
        FilePickerOptions options = new FilePickerOptions();
        options.setSelectionMode(mode);
        options.setMultipleSelection(true);
        options.setTitle(activity.getString(mode == SelectionMode.FOLDER
                ? R.string.file_manager_import_folder : R.string.file_manager_import_file));
        FilePickerCallback callback = new FilePickerCallback() {
            @Override public void onFilesSelected(@NotNull List<? extends File> files) {
                ExecutorService executor = Executors.newSingleThreadExecutor();
                executor.execute(() -> {
                    int failed = 0;
                    for (File source : files) {
                        File target = new File(currentDir, source.getName());
                        try {
                            // Do not merge into, or overwrite, existing resources.
                            if (target.exists() || source.getCanonicalPath().equals(target.getCanonicalPath())
                                    || target.getCanonicalPath().startsWith(source.getCanonicalPath() + File.separator)) {
                                failed++;
                                continue;
                            }
                            FileUtil.copyDirectory(source, target);
                        } catch (IOException e) {
                            failed++;
                        }
                    }
                    int failures = failed;
                    activity.runOnUiThread(() -> {
                        if (activity.isFinishing() || activity.isDestroyed()) return;
                        refresh.run();
                        if (failures > 0) SketchwareUtil.toastError(activity.getString(R.string.manager_import_some_failed));
                    });
                    executor.shutdown();
                });
            }
        };
        new FilePickerDialogFragment(options, callback).show(activity.getSupportFragmentManager(), "managerImportPicker");
    }
}
