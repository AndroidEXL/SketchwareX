package pro.sketchware.activities.github;

import android.annotation.SuppressLint;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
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
 * Shows every repository the signed-in user can access, with a search bar.
 * Tap opens the repository browser, long-press opens rename / delete /
 * download-zip / copy-link. The FAB creates a new repository (name, type,
 * description and an optional local folder to upload into it).
 */
public class GitHubReposActivity extends BaseAppCompatActivity {

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final List<JsonObject> repos = new ArrayList<>();
    private final List<JsonObject> displayed = new ArrayList<>();
    private ReposAdapter adapter;
    private String searchQuery = "";

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_github_repos);

        MaterialToolbar toolbar = findViewById(R.id.topAppBar);
        toolbar.setSubtitle(GitHubSession.getUserLogin(this));
        toolbar.setNavigationOnClickListener(Helper.getBackPressedClickListener(this));
        toolbar.inflateMenu(R.menu.menu_github_repos);
        toolbar.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == R.id.action_gh_sign_out) {
                confirmSignOut();
                return true;
            }
            return false;
        });

        ListView listView = findViewById(R.id.reposListView);
        adapter = new ReposAdapter();
        listView.setAdapter(adapter);
        listView.setOnItemClickListener((parent, view, position, id) ->
                openRepo(displayed.get(position)));
        listView.setOnItemLongClickListener((parent, view, position, id) -> {
            showRepoActions(displayed.get(position));
            return true;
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

        findViewById(R.id.fab).setOnClickListener(v -> showCreateSheet());

        loadRepos();
    }

    private void confirmSignOut() {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.gh_sign_out_title)
                .setMessage(R.string.gh_sign_out_msg)
                .setPositiveButton(R.string.gh_sign_out, (d, w) -> {
                    GitHubSession.signOut(this);
                    startActivity(new Intent(this, GitHubAuthActivity.class));
                    finish();
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private void loadRepos() {
        String token = GitHubSession.getToken(this);
        if (token == null) {
            startActivity(new Intent(this, GitHubAuthActivity.class));
            finish();
            return;
        }
        runOnUiThread(() -> {
            findViewById(R.id.loadingLayout).setVisibility(View.VISIBLE);
            findViewById(R.id.emptyLayout).setVisibility(View.GONE);
        });
        executor.execute(() -> {
            try {
                List<JsonObject> fetched = GitHubApiClient.listRepos(token);
                runOnUiThread(() -> {
                    repos.clear();
                    repos.addAll(fetched);
                    applySearch();
                    findViewById(R.id.loadingLayout).setVisibility(View.GONE);
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    findViewById(R.id.loadingLayout).setVisibility(View.GONE);
                    SketchwareUtil.toastError(
                            Helper.getResString(R.string.gh_load_failed, e.getMessage()));
                });
            }
        });
    }

    private void applySearch() {
        displayed.clear();
        for (JsonObject repo : repos) {
            String name = repo.get("full_name").getAsString().toLowerCase();
            String description = repo.has("description") && !repo.get("description").isJsonNull()
                    ? repo.get("description").getAsString().toLowerCase() : "";
            if (searchQuery.isEmpty()
                    || name.contains(searchQuery)
                    || description.contains(searchQuery)) {
                displayed.add(repo);
            }
        }
        adapter.notifyDataSetChanged();
        findViewById(R.id.emptyLayout).setVisibility(displayed.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private void openRepo(JsonObject repo) {
        Intent intent = new Intent(this, GitHubRepoActivity.class);
        intent.putExtra("full_name", repo.get("full_name").getAsString());
        intent.putExtra("default_branch", repo.has("default_branch")
                ? repo.get("default_branch").getAsString() : "main");
        startActivity(intent);
    }

    // ---------------------------------------------------------------- repo actions

    private void showRepoActions(JsonObject repo) {
        String fullName = repo.get("full_name").getAsString();
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        View view = getLayoutInflater().inflate(R.layout.bottom_sheet_gh_repo_actions, null, false);
        ((TextView) view.findViewById(R.id.tvTitle)).setText(fullName);

        view.findViewById(R.id.action_rename).setOnClickListener(v -> {
            dialog.dismiss();
            showRenameDialog(repo);
        });
        view.findViewById(R.id.action_delete).setOnClickListener(v -> {
            dialog.dismiss();
            confirmDeleteRepo(repo);
        });
        view.findViewById(R.id.action_download).setOnClickListener(v -> {
            dialog.dismiss();
            downloadRepoZip(repo);
        });
        view.findViewById(R.id.action_copy).setOnClickListener(v -> {
            dialog.dismiss();
            String url = repo.has("html_url") ? repo.get("html_url").getAsString()
                    : "https://github.com/" + fullName;
            ClipboardManager clipboard =
                    (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            clipboard.setPrimaryClip(ClipData.newPlainText("url", url));
            SketchwareUtil.toast(Helper.getResString(R.string.gh_link_copied));
        });

        dialog.setContentView(view);
        dialog.show();
    }

    private void showRenameDialog(JsonObject repo) {
        String fullName = repo.get("full_name").getAsString();
        String currentName = repo.get("name").getAsString();
        EditText input = new EditText(this);
        input.setText(currentName);

        new MaterialAlertDialogBuilder(this)
                .setTitle(Helper.getResString(R.string.gh_rename_title, fullName))
                .setView(input)
                .setNegativeButton(R.string.common_word_cancel, null)
                .setPositiveButton(R.string.common_word_save, (d, w) -> {
                    String newName = Helper.getText(input).trim();
                    if (newName.isEmpty() || newName.equals(currentName)) return;
                    executor.execute(() -> {
                        try {
                            JsonObject renamed = GitHubApiClient.renameRepo(
                                    GitHubSession.getToken(this), fullName, newName);
                            runOnUiThread(() -> {
                                SketchwareUtil.toast(Helper.getResString(R.string.common_word_renamed_successfully));
                                loadRepos();
                            });
                        } catch (Exception e) {
                            runOnUiThread(() -> SketchwareUtil.toastError(
                                    Helper.getResString(R.string.gh_operation_failed, e.getMessage())));
                        }
                    });
                })
                .show();
    }

    private void confirmDeleteRepo(JsonObject repo) {
        String fullName = repo.get("full_name").getAsString();
        new MaterialAlertDialogBuilder(this)
                .setTitle(Helper.getResString(R.string.gh_delete_title, fullName))
                .setMessage(R.string.gh_delete_msg)
                .setPositiveButton(R.string.common_word_delete, (d, w) ->
                        executor.execute(() -> {
                            try {
                                GitHubApiClient.deleteRepo(GitHubSession.getToken(this), fullName);
                                runOnUiThread(() -> {
                                    SketchwareUtil.toast(Helper.getResString(R.string.common_word_deleted_successfully));
                                    repos.remove(repo);
                                    applySearch();
                                });
                            } catch (Exception e) {
                                runOnUiThread(() -> SketchwareUtil.toastError(
                                        Helper.getResString(R.string.gh_operation_failed, e.getMessage())));
                            }
                        }))
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private void downloadRepoZip(JsonObject repo) {
        String fullName = repo.get("full_name").getAsString();
        String branch = repo.has("default_branch") ? repo.get("default_branch").getAsString() : "main";
        File destination = new File(
                android.os.Environment.getExternalStorageDirectory() + "/Download",
                fullName.replace('/', '_') + "-" + branch + ".zip");
        SketchwareUtil.toast(Helper.getResString(R.string.gh_download_started));
        executor.execute(() -> {
            try {
                GitHubApiClient.downloadRepoZip(GitHubSession.getToken(this), fullName, branch, destination);
                runOnUiThread(() -> SketchwareUtil.toast(
                        Helper.getResString(R.string.gh_downloaded_to, destination.getAbsolutePath())));
            } catch (Exception e) {
                runOnUiThread(() -> SketchwareUtil.toastError(
                        Helper.getResString(R.string.gh_operation_failed, e.getMessage())));
            }
        });
    }

    // ---------------------------------------------------------------- create repo sheet

    private void showCreateSheet() {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        View view = getLayoutInflater().inflate(R.layout.bottom_sheet_gh_create, null, false);

        EditText nameInput = view.findViewById(R.id.repoNameInput);
        EditText descInput = view.findViewById(R.id.repoDescInput);
        ImageView typeCheck = view.findViewById(R.id.privateCheck);
        TextView folderText = view.findViewById(R.id.folderText);
        final File[] pickedFolder = {null};
        final boolean[] isPrivate = {false};

        View typeRow = view.findViewById(R.id.privateRow);
        typeRow.setOnClickListener(v -> {
            isPrivate[0] = !isPrivate[0];
            typeCheck.setImageResource(isPrivate[0]
                    ? android.R.drawable.checkbox_on_background
                    : android.R.drawable.checkbox_off_background);
        });

        View folderRow = view.findViewById(R.id.folderRow);
        folderRow.setOnClickListener(v -> {
            FilePickerOptions options = new FilePickerOptions();
            options.setSelectionMode(SelectionMode.FOLDER);
            options.setMultipleSelection(false);
            options.setTitle(Helper.getResString(R.string.gh_pick_folder));
            new FilePickerDialogFragment(options, new FilePickerCallback() {
                @Override
                public void onFilesSelected(List<? extends File> files) {
                    if (!files.isEmpty()) {
                        pickedFolder[0] = files.get(0);
                        folderText.setText(pickedFolder[0].getAbsolutePath());
                    }
                }
            }).show(getSupportFragmentManager(), "folderPicker");
        });

        view.findViewById(R.id.createButton).setOnClickListener(v -> {
            String name = Helper.getText(nameInput).trim();
            if (name.isEmpty() || !name.matches("[A-Za-z0-9._-]+")) {
                SketchwareUtil.toastError(Helper.getResString(R.string.gh_invalid_name));
                return;
            }
            dialog.dismiss();
            createRepo(name, Helper.getText(descInput).trim(), isPrivate[0], pickedFolder[0]);
        });

        dialog.setContentView(view);
        dialog.show();
    }

    private void createRepo(String name, String description, boolean isPrivate, File uploadFolder) {
        runOnUiThread(() -> findViewById(R.id.loadingLayout).setVisibility(View.VISIBLE));
        executor.execute(() -> {
            try {
                String token = GitHubSession.getToken(this);
                JsonObject repo = GitHubApiClient.createRepo(token, name, description, isPrivate, true);
                String fullName = repo.get("full_name").getAsString();
                String branch = repo.has("default_branch") ? repo.get("default_branch").getAsString() : "main";

                if (uploadFolder != null && uploadFolder.isDirectory()) {
                    List<GitHubApiClient.TreeEntry> entries = new ArrayList<>();
                    collectLocalFiles(uploadFolder, uploadFolder, entries);
                    if (!entries.isEmpty()) {
                        GitHubApiClient.commitTreeChanges(token, fullName, branch, entries,
                                "Upload files from device");
                    }
                }
                runOnUiThread(() -> {
                    findViewById(R.id.loadingLayout).setVisibility(View.GONE);
                    SketchwareUtil.toast(Helper.getResString(R.string.gh_repo_created, fullName));
                    loadRepos();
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

    /** Walks a local folder and collects every file as a tree entry relative to repo root. */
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
                    entry.path = relative;
                    entry.content = content;
                    entries.add(entry);
                } catch (Exception ignored) {
                }
            }
        }
    }

    // ---------------------------------------------------------------- adapter

    private class ReposAdapter extends BaseAdapter {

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
                    : getLayoutInflater().inflate(R.layout.item_gh_repo, parent, false);
            JsonObject repo = getItem(position);

            ((TextView) row.findViewById(R.id.repoName)).setText(
                    repo.get("full_name").getAsString());
            String description = repo.has("description") && !repo.get("description").isJsonNull()
                    ? repo.get("description").getAsString() : "";
            ((TextView) row.findViewById(R.id.repoDesc)).setText(
                    description.isEmpty() ? getString(R.string.gh_no_description) : description);
            ImageView visibility = row.findViewById(R.id.repoVisibility);
            visibility.setImageResource(repo.get("private").getAsBoolean()
                    ? android.R.drawable.ic_lock_lock : android.R.drawable.ic_menu_share);
            ((TextView) row.findViewById(R.id.repoMeta)).setText(
                    (repo.has("language") && !repo.get("language").isJsonNull()
                            ? repo.get("language").getAsString() + " · " : "")
                            + "★ " + repo.get("stargazers_count").getAsInt());
            return row;
        }
    }
}
