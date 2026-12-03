package pro.sketchware.activities.github;

import android.os.Bundle;
import android.view.Menu;
import android.view.MenuItem;
import android.widget.Toast;

import androidx.core.content.res.ResourcesCompat;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.appbar.MaterialToolbar;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import io.github.rosemoe.sora.widget.CodeEditor;
import mod.hey.studios.util.Helper;
import pro.sketchware.R;
import pro.sketchware.utility.EditorUtils;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Edits one GitHub file in a sora-editor CodeEditor with undo/redo; Save
 * commits the new content back to the repository via the contents API.
 */
public class GitHubFileEditorActivity extends BaseAppCompatActivity {

    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    private String token;
    private String fullName;
    private String branch;
    private String path;
    private String fileSha;
    private CodeEditor editor;
    private MenuItem undoItem;
    private MenuItem redoItem;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_github_editor);

        token = GitHubSession.getToken(this);
        fullName = getIntent().getStringExtra("full_name");
        branch = getIntent().getStringExtra("branch");
        path = getIntent().getStringExtra("path");

        MaterialToolbar toolbar = findViewById(R.id.topAppBar);
        toolbar.setTitle(path.substring(path.lastIndexOf('/') + 1));
        toolbar.setSubtitle(fullName + " · " + branch);
        toolbar.setNavigationOnClickListener(Helper.getBackPressedClickListener(this));
        toolbar.inflateMenu(R.menu.menu_github_editor);
        toolbar.setOnMenuItemClickListener(this::onMenuItemClick);
        undoItem = toolbar.getMenu().findItem(R.id.action_undo);
        redoItem = toolbar.getMenu().findItem(R.id.action_redo);

        editor = findViewById(R.id.codeEditor);
        editor.setTextSize(14);
        applyEditorLanguage();

        // Update the undo/redo affordances on every content change
        editor.subscribeEvent(io.github.rosemoe.sora.event.ContentChangeEvent.class,
                (event, unsubscribe) -> runOnUiThread(this::updateUndoRedoEnabled));

        loadContent();
    }

    /** Uses the matching textmate/java config when possible, else the material scheme. */
    private void applyEditorLanguage() {
        try {
            String lower = path.toLowerCase(java.util.Locale.US);
            if (lower.endsWith(".xml") || lower.endsWith(".html")) {
                EditorUtils.loadXmlConfig(editor);
            } else if (lower.endsWith(".java") || lower.endsWith(".kt")) {
                EditorUtils.loadJavaConfig(editor);
            } else {
                editor.setColorScheme(EditorUtils.getMaterialStyledScheme(editor));
            }
        } catch (Exception e) {
            editor.setColorScheme(EditorUtils.getMaterialStyledScheme(editor));
        }
    }

    private void loadContent() {
        runOnUiThread(() -> findViewById(R.id.loadingLayout).setVisibility(android.view.View.VISIBLE));
        executor.execute(() -> {
            try {
                String[] result = GitHubApiClient.getFileContent(token, fullName, path, branch);
                fileSha = result[1];
                runOnUiThread(() -> {
                    findViewById(R.id.loadingLayout).setVisibility(android.view.View.GONE);
                    editor.setText(result[0]);
                    updateUndoRedoEnabled();
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    findViewById(R.id.loadingLayout).setVisibility(android.view.View.GONE);
                    SketchwareUtil.toastError(
                            Helper.getResString(R.string.gh_operation_failed, e.getMessage()));
                });
            }
        });
    }

    private boolean onMenuItemClick(MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.action_save) {
            save();
            return true;
        } else if (id == R.id.action_undo) {
            editor.undo();
            updateUndoRedoEnabled();
            return true;
        } else if (id == R.id.action_redo) {
            editor.redo();
            updateUndoRedoEnabled();
            return true;
        }
        return false;
    }

    private void updateUndoRedoEnabled() {
        if (undoItem != null) {
            undoItem.setEnabled(editor.canUndo());
        }
        if (redoItem != null) {
            redoItem.setEnabled(editor.canRedo());
        }
    }

    private void save() {
        String content = editor.getText().toString();
        findViewById(R.id.loadingLayout).setVisibility(android.view.View.VISIBLE);
        executor.execute(() -> {
            try {
                // re-fetch the sha: the file may have changed since we opened it
                String[] latest = GitHubApiClient.getFileContent(token, fullName, path, branch);
                GitHubApiClient.putFileContent(token, fullName, path, content,
                        "Update " + path + " (mobile editor)", branch, latest[1]);
                fileSha = latest[1];
                runOnUiThread(() -> {
                    findViewById(R.id.loadingLayout).setVisibility(android.view.View.GONE);
                    SketchwareUtil.toast(Helper.getResString(R.string.gh_file_saved));
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    findViewById(R.id.loadingLayout).setVisibility(android.view.View.GONE);
                    SketchwareUtil.toastError(
                            Helper.getResString(R.string.gh_operation_failed, e.getMessage()));
                });
            }
        });
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        executor.shutdownNow();
    }
}
