package pro.sketchware.activities.filemanager;

import android.annotation.SuppressLint;
import android.view.ViewGroup;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.SearchView;
import androidx.recyclerview.widget.RecyclerView;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import dev.pranav.filepicker.FilePickerCallback;
import dev.pranav.filepicker.FilePickerDialogFragment;
import dev.pranav.filepicker.FilePickerOptions;
import dev.pranav.filepicker.SelectionMode;
import mod.hey.studios.util.Helper;
import pro.sketchware.R;
import pro.sketchware.databinding.DialogInputLayoutBinding;
import pro.sketchware.databinding.ItemFileManagerEntryBinding;
import pro.sketchware.utility.FileUtil;
import pro.sketchware.utility.SketchwareUtil;

public class FileManagerActivity extends BaseAppCompatActivity {

    private String sc_id;
    private File projectRoot;
    private File currentDir;
    private FileManagerAdapter adapter;
    private SearchView searchView;
    private MaterialToolbar toolbar;
    private String currentQuery = "";
    private final ArrayList<File> displayedEntries = new ArrayList<>();

    @Override
    public void onCreate(Bundle savedInstanceState) {
        enableEdgeToEdgeNoContrast();
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_file_manager);

        sc_id = getIntent().getStringExtra("sc_id");
        Helper.fixFileprovider();

        projectRoot = new File(Environment.getExternalStorageDirectory(),
                ".sketchware/mysc/" + sc_id);
        if (!FileUtil.isExistFile(projectRoot.getAbsolutePath())) {
            FileUtil.makeDir(projectRoot.getAbsolutePath());
        }
        currentDir = projectRoot;

        setupUI();

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (Objects.equals(Uri.fromFile(currentDir).getPath(), Uri.fromFile(projectRoot).getPath())) {
                    finish();
                } else {
                    currentDir = currentDir.getParentFile() != null ? currentDir.getParentFile() : projectRoot;
                    refresh();
                }
            }
        });

        refresh();
    }

    private void setupUI() {
        toolbar = findViewById(R.id.topAppBar);
        toolbar.setNavigationOnClickListener(Helper.getBackPressedClickListener(this));

        searchView = findViewById(R.id.searchView);
        searchView.setOnQueryTextListener(new SearchView.OnQueryTextListener() {
            @Override
            public boolean onQueryTextSubmit(String query) {
                return false;
            }

            @Override
            public boolean onQueryTextChange(String newText) {
                currentQuery = newText == null ? "" : newText.trim();
                applyFilter(currentQuery);
                return true;
            }
        });

        RecyclerView recyclerView = findViewById(R.id.filesRecyclerView);
        adapter = new FileManagerAdapter();
        recyclerView.setAdapter(adapter);

        // FAB opens the add-options bottom sheet
        findViewById(R.id.fab).setOnClickListener(v -> {
            new FileManagerOptionsBottomSheet().show(getSupportFragmentManager(), "fileManagerOptions");
        });
    }

    private void refresh() {
        displayedEntries.clear();

        List<File> files = new ArrayList<>();
        File[] children = currentDir.listFiles();
        if (children != null) {
            Collections.addAll(files, children);
        }
        // Folders first, then alphabetical
        Collections.sort(files, (a, b) -> {
            if (a.isDirectory() != b.isDirectory()) {
                return a.isDirectory() ? -1 : 1;
            }
            return a.getName().compareToIgnoreCase(b.getName());
        });
        displayedEntries.addAll(files);

        updateToolbarSubtitle();
        adapter.notifyDataSetChanged();
        updateEmptyState();
    }

    private void applyFilter(String query) {
        if (query == null || query.trim().isEmpty()) {
            refresh();
            return;
        }

        String needle = query.trim().toLowerCase();
        displayedEntries.clear();
        searchRecursively(currentDir, needle);

        adapter.notifyDataSetChanged();
        updateEmptyState();
    }

    private void searchRecursively(File dir, String needle) {
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (child.getName().toLowerCase().contains(needle)) {
                displayedEntries.add(child);
            }
            if (child.isDirectory()) {
                searchRecursively(child, needle);
            }
        }
    }

    private void updateToolbarSubtitle() {
        String relative = currentDir.getAbsolutePath()
                .replace(projectRoot.getAbsolutePath(), "")
                .replace(File.separator, " / ").trim();
        toolbar.setSubtitle(relative.isEmpty() ? null : relative);
    }

    private void updateEmptyState() {
        findViewById(R.id.noContentLayout)
                .setVisibility(displayedEntries.isEmpty() ? View.VISIBLE : View.GONE);
    }

    //region Bottom sheet callbacks

    public void onAddOptionSelected(int optionId) {
        if (optionId == R.id.action_create_file) {
            showCreateDialog(true);
        } else if (optionId == R.id.action_create_folder) {
            showCreateDialog(false);
        } else if (optionId == R.id.action_import_file) {
            showImportPicker(SelectionMode.FILE);
        } else if (optionId == R.id.action_import_folder) {
            showImportPicker(SelectionMode.FOLDER);
        }
    }

    public void onItemActionSelected(File target, int actionId) {
        if (actionId == R.id.action_rename) {
            showRenameDialog(target);
        } else if (actionId == R.id.action_delete) {
            showDeleteConfirmation(target);
        }
    }

    //endregion

    private void showCreateDialog(boolean isFile) {
        DialogInputLayoutBinding dialogBinding = DialogInputLayoutBinding.inflate(getLayoutInflater());
        var inputText = dialogBinding.inputText;

        var dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(Helper.getResString(isFile
                        ? R.string.file_manager_create_file
                        : R.string.file_manager_create_folder))
                .setView(dialogBinding.getRoot())
                .setNegativeButton(R.string.common_word_cancel, (dialogInterface, i) -> dialogInterface.dismiss())
                .setPositiveButton(R.string.common_word_create, null)
                .create();

        dialog.setOnShowListener(dialogInterface -> {
            Button positiveButton = ((AlertDialog) dialogInterface).getButton(AlertDialog.BUTTON_POSITIVE);
            positiveButton.setOnClickListener(view -> {
                String name = Helper.getText(inputText).trim();

                if (name.isEmpty()) {
                    SketchwareUtil.toastError(Helper.getResString(R.string.manage_assets_invalid_name));
                    return;
                }

                File destination = new File(currentDir, name);
                if (destination.exists()) {
                    SketchwareUtil.toastError(Helper.getResString(R.string.file_manager_file_already_exists));
                    return;
                }

                if (isFile) {
                    FileUtil.writeFile(destination.getAbsolutePath(), "");
                } else {
                    FileUtil.makeDir(destination.getAbsolutePath());
                }

                refresh();
                SketchwareUtil.toast(Helper.getResString(R.string.manage_assets_file_created_successfully));
                dialogInterface.dismiss();
            });
        });

        dialog.show();
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        inputText.requestFocus();
    }

    private void showImportPicker(SelectionMode mode) {
        FilePickerOptions options = new FilePickerOptions();
        options.setSelectionMode(mode);
        options.setMultipleSelection(true);
        options.setTitle(Helper.getResString(mode == SelectionMode.FILE
                ? R.string.file_manager_import_file
                : R.string.file_manager_import_folder));

        FilePickerCallback callback = new FilePickerCallback() {
            @Override
            public void onFilesSelected(@NotNull List<? extends File> files) {
                ExecutorService executor = Executors.newSingleThreadExecutor();
                executor.execute(() -> {
                    for (File file : files) {
                        try {
                            File destination = new File(currentDir, file.getName());
                            if (mode == SelectionMode.FOLDER) {
                                FileUtil.copyDirectory(file, destination);
                            } else {
                                FileUtil.copyFile(file.getAbsolutePath(), destination.getAbsolutePath());
                            }
                        } catch (IOException e) {
                            runOnUiThread(() -> SketchwareUtil.toastError(
                                    Helper.getResString(R.string.manage_assets_import_file_failed, e.getMessage())));
                        }
                    }
                    runOnUiThread(FileManagerActivity.this::refresh);
                    executor.shutdown();
                });
            }
        };

        new FilePickerDialogFragment(options, callback).show(getSupportFragmentManager(), "filePicker");
    }

    private void showRenameDialog(File target) {
        DialogInputLayoutBinding dialogBinding = DialogInputLayoutBinding.inflate(getLayoutInflater());
        var inputText = dialogBinding.inputText;
        inputText.setText(target.getName());

        var dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(Helper.getResString(R.string.manage_assets_rename_item_title, target.getName()))
                .setView(dialogBinding.getRoot())
                .setNegativeButton(R.string.common_word_cancel, (dialogInterface, i) -> dialogInterface.dismiss())
                .setPositiveButton(R.string.file_manager_rename, (dialogInterface, i) -> {
                    String newName = Helper.getText(inputText).trim();
                    if (!newName.isEmpty() && !newName.equals(target.getName())) {
                        File destination = new File(currentDir, newName);
                        if (destination.exists()) {
                            SketchwareUtil.toastError(Helper.getResString(R.string.file_manager_file_already_exists));
                        } else {
                            FileUtil.renameFile(target.getAbsolutePath(), destination.getAbsolutePath());
                            refresh();
                            SketchwareUtil.toast(Helper.getResString(R.string.common_word_renamed_successfully));
                        }
                    }
                    dialogInterface.dismiss();
                })
                .create();

        dialog.show();
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        inputText.requestFocus();
    }

    private void showDeleteConfirmation(File target) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(Helper.getResString(R.string.common_delete_item_title, target.getName()))
                .setMessage(Helper.getResString(target.isDirectory()
                        ? R.string.common_delete_folder_question
                        : R.string.common_delete_file_question)
                        + " " + Helper.getResString(R.string.common_action_cannot_be_undone))
                .setPositiveButton(R.string.common_word_delete, (dialog, which) -> {
                    FileUtil.deleteFile(target.getAbsolutePath());
                    refresh();
                    SketchwareUtil.toast(Helper.getResString(R.string.common_word_deleted_successfully));
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .create()
                .show();
    }

    private class FileManagerAdapter extends RecyclerView.Adapter<FileManagerViewHolder> {

        @NonNull
        @Override
        public FileManagerViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            ItemFileManagerEntryBinding binding = ItemFileManagerEntryBinding.inflate(
                    getLayoutInflater(), parent, false);
            return new FileManagerViewHolder(binding);
        }

        @Override
        public void onBindViewHolder(@NonNull FileManagerViewHolder holder, int position) {
            holder.bind(displayedEntries.get(position));
        }

        @Override
        public int getItemCount() {
            return displayedEntries.size();
        }
    }

    private class FileManagerViewHolder extends RecyclerView.ViewHolder {
        private final ItemFileManagerEntryBinding binding;

        public FileManagerViewHolder(ItemFileManagerEntryBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }

        void bind(File file) {
            boolean isFolder = file.isDirectory();

            binding.imgIcon.setImageResource(isFolder
                    ? R.drawable.ic_mtrl_folder
                    : R.drawable.ic_mtrl_file_present);
            binding.tvName.setText(file.getName());

            // While searching, show the path of each match relative to the project root
            if (!currentQuery.isEmpty()) {
                binding.tvPath.setVisibility(View.VISIBLE);
                binding.tvPath.setText(file.getParentFile().getAbsolutePath()
                        .replace(projectRoot.getAbsolutePath(), "")
                        .replace(File.separator, " / ").trim());
            } else {
                binding.tvPath.setVisibility(View.GONE);
            }

            binding.getRoot().setOnClickListener(v -> {
                if (file.isDirectory()) {
                    currentDir = file;
                    if (!currentQuery.isEmpty()) {
                        currentQuery = "";
                        searchView.setQuery("", false);
                        searchView.clearFocus();
                    }
                    refresh();
                }
            });

            binding.getRoot().setOnLongClickListener(v -> {
                FileManagerItemActionsBottomSheet sheet =
                        FileManagerItemActionsBottomSheet.newInstance(file.getAbsolutePath());
                sheet.show(getSupportFragmentManager(), "fileManagerItemActions");
                return true;
            });
        }
    }
}
