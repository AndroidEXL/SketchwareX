package pro.sketchware.activities.github;

import android.annotation.SuppressLint;
import android.content.Intent;
import android.os.Bundle;
import android.os.Environment;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.widget.SearchView;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.gson.JsonObject;


import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import dev.pranav.filepicker.FilePickerCallback;
import dev.pranav.filepicker.FilePickerDialogFragment;
import dev.pranav.filepicker.FilePickerOptions;
import dev.pranav.filepicker.SelectionMode;
import mod.hey.studios.util.Helper;
import pro.sketchware.R;
import pro.sketchware.utility.FileUtil;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Repository content browser. Shows files/folders of the current path (folders
 * first), with an in-repo search bar. Tap opens files in the code editor,
 * long-press opens download / delete / replace-from-phone. The FAB imports
 * files or folders from the phone or creates files and folders.
 */
public class GitHubRepoActivity extends BaseAppCompatActivity {

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private String token;
    private String fullName;
    private String branch;
    private String currentPath = "";
    private final List<JsonObject> entries = new ArrayList<>();
    private final List<JsonObject> displayed = new ArrayList<>();
    private String searchQuery = "";
    private ContentAdapter adapter;

    @SuppressLint("NonConstantResourceId")
    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_github_repo);

        token = GitHubSession.getToken(this);
        fullName = getIntent().getStringExtra("full_name");
        branch = getIntent().getStringExtra("default_branch");
        if (branch == null || branch.isEmpty()) branch = "main";

        MaterialToolbar toolbar = findViewById(R.id.topAppBar);
        toolbar.setTitle(fullName);
        toolbar.setNavigationOnClickListener(v -> {
            if (!currentPath.isEmpty()) {
                currentPath = currentPath.substring(0,
                        Math.max(0, currentPath.lastIndexOf('/')));
                loadContents();
            } else {
                finish();
            }
        });

        SearchView searchView = findViewById(R.id.searchView);
        searchView.setOnQueryTextListener(new SearchView.OnQueryTextListener() {
            @Override
            public boolean onQueryTextSubmit(String query) {
                return false;
            }

            @Override
            public boolean onQueryTextChange(String newText) {
                searchQuery = newText == null ? "" : newText.trim().toLowerCase();
                applySearch();
                return true;
            }
        });

        ListView listView = findViewById(R.id.contentListView);
        adapter = new ContentAdapter();
        listView.setAdapter(adapter);
        listView.setOnItemClickListener((parent, view, position, id) ->
                openEntry(displayed.get(position)));
        listView.setOnItemLongClickListener((parent, view, position, id) -> {
            showItemActions(displayed.get(position));
            return true;
        });

        findViewById(R.id.fab).setOnClickListener(v -> showAddSheet());

        loadContents();
    }

    /** System back walks up the repo tree; only back at the repo root exits. */
    @Override
    public void onBackPressed() {
        if (!currentPath.isEmpty()) {
            currentPath = currentPath.substring(0,
                    Math.max(0, currentPath.lastIndexOf('/')));
            searchQuery = "";
            ((SearchView) findViewById(R.id.searchView)).setQuery("", false);
            loadContents();
        } else {
            super.onBackPressed();
        }
    }

    private void loadContents() {
        runOnUiThread(() -> {
            findViewById(R.id.loadingLayout).setVisibility(View.VISIBLE);
            ((MaterialToolbar) findViewById(R.id.topAppBar))
                    .setSubtitle(currentPath.isEmpty() ? branch : currentPath);
        });
        executor.execute(() -> {
            try {
                List<JsonObject> fetched = GitHubApiClient.listContents(token, fullName, currentPath, branch);
                runOnUiThread(() -> {
                    entries.clear();
                    entries.addAll(fetched);
                    // folders first, then name
                    Collections.sort(entries, (a, b) -> {
                        boolean da = "dir".equals(a.get("type").getAsString());
                        boolean db = "dir".equals(b.get("type").getAsString());
                        if (da != db) return da ? -1 : 1;
                        return a.get("name").getAsString().compareToIgnoreCase(b.get("name").getAsString());
                    });
                    applySearch();
                    findViewById(R.id.loadingLayout).setVisibility(View.GONE);
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    findViewById(R.id.loadingLayout).setVisibility(View.GONE);
                    SketchwareUtil.toastError(
                            Helper.getResString(R.string.gh_operation_failed, e.getMessage()));
                });
            }
        });
    }

    private void applySearch() {
        displayed.clear();
        for (JsonObject entry : entries) {
            String name = entry.get("name").getAsString().toLowerCase();
            if (searchQuery.isEmpty() || name.contains(searchQuery)) {
                displayed.add(entry);
            }
        }
        adapter.notifyDataSetChanged();
        findViewById(R.id.emptyLayout).setVisibility(displayed.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private String entryPath(JsonObject entry) {
        return entry.get("path").getAsString();
    }

    private void openEntry(JsonObject entry) {
        String type = entry.get("type").getAsString();
        if ("dir".equals(type)) {
            currentPath = entryPath(entry);
            searchQuery = "";
            ((SearchView) findViewById(R.id.searchView)).setQuery("", false);
            loadContents();
        } else {
            openEditor(entry);
        }
    }

    private void openEditor(JsonObject entry) {
        Intent intent = new Intent(this, GitHubFileEditorActivity.class);
        intent.putExtra("full_name", fullName);
        intent.putExtra("branch", branch);
        intent.putExtra("path", entryPath(entry));
        startActivity(intent);
    }

    // ---------------------------------------------------------------- long-press actions

    private void showItemActions(JsonObject entry) {
        String path = entryPath(entry);
        boolean isDir = "dir".equals(entry.get("type").getAsString());
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        View view = getLayoutInflater().inflate(R.layout.bottom_sheet_gh_item_actions, null, false);
        ((TextView) view.findViewById(R.id.tvTitle)).setText(path);
        ((ImageView) view.findViewById(R.id.actionDownloadIcon)).setImageResource(
                isDir ? R.drawable.ic_mtrl_download : R.drawable.ic_mtrl_download);
        ((TextView) view.findViewById(R.id.actionDownloadText)).setText(
                isDir ? R.string.gh_item_download_folder : R.string.gh_item_download_file);

        view.findViewById(R.id.action_download).setOnClickListener(v -> {
            dialog.dismiss();
            if (isDir) {
                SketchwareUtil.toastError(Helper.getResString(R.string.gh_folder_download_unsupported));
            } else {
                downloadFile(entry);
            }
        });
        view.findViewById(R.id.action_delete).setOnClickListener(v -> {
            dialog.dismiss();
            confirmDelete(entry);
        });
        view.findViewById(R.id.action_replace).setOnClickListener(v -> {
            dialog.dismiss();
            if (isDir) {
                SketchwareUtil.toastError(Helper.getResString(R.string.gh_replace_file_only));
            } else {
                pickLocalFileForReplace(entry);
            }
        });

        dialog.setContentView(view);
        dialog.show();
    }

    private void downloadFile(JsonObject entry) {
        String name = entry.get("name").getAsString();
        String url = entry.has("download_url") && !entry.get("download_url").isJsonNull()
                ? entry.get("download_url").getAsString() : null;
        if (url == null) return;
        File destination = new File(Environment.getExternalStorageDirectory() + "/Download", name);
        SketchwareUtil.toast(Helper.getResString(R.string.gh_download_started));
        executor.execute(() -> {
            try {
                GitHubApiClient.downloadRawFile(token, url, destination);
                runOnUiThread(() -> SketchwareUtil.toast(
                        Helper.getResString(R.string.gh_downloaded_to, destination.getAbsolutePath())));
            } catch (Exception e) {
                runOnUiThread(() -> SketchwareUtil.toastError(
                        Helper.getResString(R.string.gh_operation_failed, e.getMessage())));
            }
        });
    }

    private void confirmDelete(JsonObject entry) {
        String path = entryPath(entry);
        boolean isDir = "dir".equals(entry.get("type").getAsString());
        new MaterialAlertDialogBuilder(this)
                .setTitle(Helper.getResString(R.string.gh_delete_item_title, path))
                .setMessage(isDir ? R.string.gh_delete_folder_msg : R.string.gh_delete_file_msg)
                .setPositiveButton(R.string.common_word_delete, (d, w) ->
                        executor.execute(() -> {
                            try {
                                if (isDir) {
                                    List<GitHubApiClient.TreeEntry> deletions = new ArrayList<>();
                                    collectRepoTreeDeletions(path, deletions);
                                    GitHubApiClient.commitTreeChanges(token, fullName, branch,
                                            deletions, "Delete " + path);
                                } else {
                                    String[] content = GitHubApiClient.getFileContent(
                                            token, fullName, path, branch);
                                    GitHubApiClient.deleteFile(token, fullName, path,
                                            content[1], "Delete " + path, branch);
                                }
                                runOnUiThread(() -> {
                                    SketchwareUtil.toast(Helper.getResString(R.string.common_word_deleted_successfully));
                                    loadContents();
                                });
                            } catch (Exception e) {
                                runOnUiThread(() -> SketchwareUtil.toastError(
                                        Helper.getResString(R.string.gh_operation_failed, e.getMessage())));
                            }
                        }))
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    /** Collects every file under repoPath for a one-commit tree deletion. */
    private void collectRepoTreeDeletions(String repoPath,
                                          List<GitHubApiClient.TreeEntry> deletions) throws Exception {
        List<JsonObject> children = GitHubApiClient.listContents(token, fullName, repoPath, branch);
        for (JsonObject child : children) {
            String childPath = child.get("path").getAsString();
            if ("dir".equals(child.get("type").getAsString())) {
                collectRepoTreeDeletions(childPath, deletions);
            } else {
                GitHubApiClient.TreeEntry entry = new GitHubApiClient.TreeEntry();
                entry.path = childPath;
                entry.delete = true;
                deletions.add(entry);
            }
        }
    }

    private void pickLocalFileForReplace(JsonObject entry) {
        String path = entryPath(entry);
        FilePickerOptions options = new FilePickerOptions();
        options.setSelectionMode(SelectionMode.FILE);
        options.setMultipleSelection(false);
        options.setTitle(Helper.getResString(R.string.gh_pick_file));
        new FilePickerDialogFragment(options, new FilePickerCallback() {
            @Override
            public void onFilesSelected(List<? extends File> files) {
                if (files.isEmpty()) return;
                executor.execute(() -> {
                    try {
                        String content = FileUtil.readFile(files.get(0).getAbsolutePath());
                        String[] existing = GitHubApiClient.getFileContent(token, fullName, path, branch);
                        GitHubApiClient.putFileContent(token, fullName, path, content,
                                "Replace " + path + " from device", branch, existing[1]);
                        runOnUiThread(() -> SketchwareUtil.toast(
                                Helper.getResString(R.string.gh_file_replaced, path)));
                    } catch (Exception e) {
                        runOnUiThread(() -> SketchwareUtil.toastError(
                                Helper.getResString(R.string.gh_operation_failed, e.getMessage())));
                    }
                });
            }
        }).show(getSupportFragmentManager(), "filePicker");
    }

    // ---------------------------------------------------------------- FAB add sheet

    private void showAddSheet() {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        View view = getLayoutInflater().inflate(R.layout.bottom_sheet_gh_add, null, false);

        view.findViewById(R.id.action_import_file).setOnClickListener(v -> {
            dialog.dismiss();
            importFromPhone(SelectionMode.FILE, false);
        });
        view.findViewById(R.id.action_create_file).setOnClickListener(v -> {
            dialog.dismiss();
            showNameDialog(true);
        });
        view.findViewById(R.id.action_create_folder).setOnClickListener(v -> {
            dialog.dismiss();
            showNameDialog(false);
        });
        view.findViewById(R.id.action_import_folder).setOnClickListener(v -> {
            dialog.dismiss();
            importFromPhone(SelectionMode.FOLDER, true);
        });

        dialog.setContentView(view);
        dialog.show();
    }

    private void importFromPhone(SelectionMode mode, boolean isFolder) {
        FilePickerOptions options = new FilePickerOptions();
        options.setSelectionMode(mode);
        options.setMultipleSelection(true);
        options.setTitle(Helper.getResString(isFolder
                ? R.string.gh_pick_folder : R.string.gh_pick_file));
        new FilePickerDialogFragment(options, new FilePickerCallback() {
            @Override
            public void onFilesSelected(List<? extends File> files) {
                executor.execute(() -> {
                    try {
                        List<GitHubApiClient.TreeEntry> entries = new ArrayList<>();
                        if (isFolder) {
                            for (File folder : files) {
                                collectLocalFiles(folder, folder, entries);
                            }
                        } else {
                            for (File file : files) {
                                GitHubApiClient.TreeEntry entry = new GitHubApiClient.TreeEntry();
                                entry.path = (currentPath.isEmpty() ? "" : currentPath + "/")
                                        + file.getName();
                                entry.content = FileUtil.readFile(file.getAbsolutePath());
                                entries.add(entry);
                            }
                        }
                        if (!entries.isEmpty()) {
                            GitHubApiClient.commitTreeChanges(token, fullName, branch, entries,
                                    "Import from device");
                        }
                        runOnUiThread(() -> {
                            SketchwareUtil.toast(Helper.getResString(R.string.gh_import_done));
                            loadContents();
                        });
                    } catch (Exception e) {
                        runOnUiThread(() -> SketchwareUtil.toastError(
                                Helper.getResString(R.string.gh_operation_failed, e.getMessage())));
                    }
                });
            }
        }).show(getSupportFragmentManager(), "ghImport");
    }

    private void collectLocalFiles(File rootFolder, File current,
                                   List<GitHubApiClient.TreeEntry> entries) {
        File[] children = current.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (child.isDirectory()) {
                collectLocalFiles(rootFolder, child, entries);
            } else {
                try {
                    String content = FileUtil.readFile(child.getAbsolutePath());
                    String relative = rootFolder.toPath().relativize(child.toPath())
                            .toString().replace(File.separatorChar, '/');
                    GitHubApiClient.TreeEntry entry = new GitHubApiClient.TreeEntry();
                    entry.path = (currentPath.isEmpty() ? "" : currentPath + "/") + relative;
                    entry.content = content;
                    entries.add(entry);
                } catch (Exception ignored) {
                }
            }
        }
    }

    /** Creates a file (empty) or a folder (via a .gitkeep placeholder, GitHub has no empty dirs). */
    private void showNameDialog(boolean isFile) {
        EditText input = new EditText(this);
        input.setHint(isFile ? R.string.gh_name_file_hint : R.string.gh_name_folder_hint);

        new MaterialAlertDialogBuilder(this)
                .setTitle(isFile ? R.string.gh_create_file_title : R.string.gh_create_folder_title)
                .setView(input)
                .setNegativeButton(R.string.common_word_cancel, null)
                .setPositiveButton(R.string.common_word_create, (d, w) -> {
                    String name = Helper.getText(input).trim();
                    if (name.isEmpty()) return;
                    String path = (currentPath.isEmpty() ? "" : currentPath + "/") + name;
                    executor.execute(() -> {
                        try {
                            if (isFile) {
                                GitHubApiClient.putFileContent(token, fullName, path, "",
                                        "Create " + path, branch, null);
                            } else {
                                GitHubApiClient.putFileContent(token, fullName, path + "/.gitkeep", "",
                                        "Create folder " + path, branch, null);
                            }
                            runOnUiThread(() -> {
                                SketchwareUtil.toast(Helper.getResString(R.string.common_word_create));
                                loadContents();
                            });
                        } catch (Exception e) {
                            runOnUiThread(() -> SketchwareUtil.toastError(
                                    Helper.getResString(R.string.gh_operation_failed, e.getMessage())));
                        }
                    });
                })
                .show();
    }

    // ---------------------------------------------------------------- adapter

    private class ContentAdapter extends BaseAdapter {

        @Override
        public int getCount() {
            return displayed.size();
        }

        @Override
        public JsonObject getItem(int position) {
            return displayed.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @SuppressLint("SetTextI18n")
        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            View row = convertView != null ? convertView
                    : getLayoutInflater().inflate(R.layout.item_gh_content, parent, false);
            JsonObject entry = getItem(position);
            boolean isDir = "dir".equals(entry.get("type").getAsString());

            ((ImageView) row.findViewById(R.id.itemIcon)).setImageResource(
                    isDir ? R.drawable.ic_mtrl_folder : R.drawable.ic_mtrl_file_present);
            ((TextView) row.findViewById(R.id.itemName)).setText(entry.get("name").getAsString());
            TextView size = row.findViewById(R.id.itemSize);
            size.setText(isDir ? "" : formatSize(entry.get("size").getAsLong()));
            return row;
        }

        private String formatSize(long bytes) {
            if (bytes < 1024) return bytes + " B";
            if (bytes < 1024 * 1024) return (bytes / 1024) + " KB";
            return String.format(java.util.Locale.US, "%.1f MB", bytes / 1024f / 1024f);
        }
    }
}
