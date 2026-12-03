package com.besome.sketch.editor.manage.common;

import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.fragment.app.FragmentActivity;

import com.besome.sketch.beans.ProjectResourceBean;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.jetbrains.annotations.NotNull;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.nio.file.Files;
import a.a.a.uq;

import dev.pranav.filepicker.FilePickerCallback;
import dev.pranav.filepicker.FilePickerDialogFragment;
import dev.pranav.filepicker.FilePickerOptions;
import dev.pranav.filepicker.SelectionMode;
import pro.sketchware.R;
import pro.sketchware.activities.filemanager.ManagerAddOptions;
import pro.sketchware.utility.FileUtil;
import pro.sketchware.utility.SketchwareUtil;

/** Real project folders, with flat resource mirrors for Sketchware's existing resource pipeline. */
public final class ResourceFolders {
    private static final String INDEX_FILE = ".sketchware-folders.json";
    // BackupFactory archives files, not empty directories. Keep empty folders in backups.
    private static final String FOLDER_MARKER = ".sketchware-folder";
    private final FragmentActivity activity;
    private final File root;
    private final boolean fonts;
    private final Map<String, String> folders = new HashMap<>();
    private final LinearLayout navigation;
    private final Consumer<String> onFolderChanged;
    private String current = "";

    public ResourceFolders(FragmentActivity activity, String path, boolean fonts, LinearLayout container,
                           String initial, Consumer<String> onFolderChanged) {
        this.activity = activity;
        this.root = new File(path);
        this.fonts = fonts;
        this.onFolderChanged = onFolderChanged;
        if (!root.exists()) root.mkdirs();
        load();
        if (initial != null && isFolderSafe(initial)) current = initial;
        navigation = new LinearLayout(activity);
        navigation.setOrientation(LinearLayout.VERTICAL);
        container.addView(navigation, 0);
        refreshNavigation();
    }

    public String current() { return current; }
    public String folderOf(String name) { return folders.getOrDefault(name, ""); }

    public boolean assign(String name, String folder) {
        if (!isFolderSafe(folder)) folder = "";
        String previous = folders.get(name);
        if (folder.isEmpty()) folders.remove(name); else folders.put(name, folder);
        if (save()) return true;
        if (previous == null) folders.remove(name); else folders.put(name, previous);
        SketchwareUtil.toastError(activity.getString(R.string.manager_folder_index_error));
        return false;
    }

    public boolean forget(ProjectResourceBean bean) {
        String folder = folderOf(bean.resName);
        folders.remove(bean.resName);
        if (!save()) {
            if (!folder.isEmpty()) folders.put(bean.resName, folder);
            SketchwareUtil.toastError(activity.getString(R.string.manager_folder_index_error));
            return false;
        }
        if (!folder.isEmpty()) {
            File mirror = new File(new File(root, folder), filename(bean));
            if (mirror.isFile()) mirror.delete();
        }
        return true;
    }

    /** Existing Sketchware code still sees root/name.ext; folder contains the actual mirrored file. */
    public void syncMirror(ProjectResourceBean bean) throws IOException {
        String folder = folderOf(bean.resName);
        if (folder.isEmpty()) return;
        if (!isFolderSafe(folder)) throw new IOException("Invalid resource folder");
        File source = new File(root, filename(bean));
        File destination = new File(new File(root, folder), filename(bean));
        if (!source.isFile()) throw new IOException("Resource file not found");
        copyAtomically(source, destination);
    }

    /** Never remove the existing resource until its replacement is fully copied. */
    public void saveNewResource(ProjectResourceBean bean) throws IOException {
        File source = new File(bean.resFullName);
        if (!source.isFile()) throw new IOException("Source file not found");
        copyAtomically(source, new File(root, filename(bean)));
        syncMirror(bean);
    }

    private static void copyAtomically(File source, File destination) throws IOException {
        File parent = destination.getParentFile();
        if (parent == null || (!parent.isDirectory() && !parent.mkdirs())) throw new IOException("Missing folder");
        File temporary = File.createTempFile(".resource-", ".tmp", parent);
        try {
            FileUtil.copyDirectory(source, temporary);
            if (!temporary.renameTo(destination)) throw new IOException("Cannot replace resource");
        } finally {
            temporary.delete();
        }
    }

    private String filename(ProjectResourceBean bean) {
        if (bean.resName == null || bean.resName.contains("/") || bean.resName.contains("\\")
                || bean.resName.equals(".") || bean.resName.equals("..")) throw new IllegalArgumentException("Invalid resource name");
        String path = bean.resFullName == null ? "" : new File(bean.resFullName).getName();
        int dot = path.lastIndexOf('.');
        return bean.resName + (dot < 0 ? "" : path.substring(dot).toLowerCase(Locale.ROOT));
    }

    private boolean isFolderSafe(String folder) {
        if (folder == null || folder.startsWith("/") || folder.contains("\\")) return false;
        try {
            File target = folder.isEmpty() ? root : new File(root, folder);
            String base = root.getCanonicalPath();
            String resolved = target.getCanonicalPath();
            return (resolved.equals(base) || resolved.startsWith(base + File.separator)) && target.isDirectory();
        } catch (IOException e) { return false; }
    }

    public void createFolder(Runnable changed) {
        File dir = current.isEmpty() ? root : new File(root, current);
        ManagerAddOptions.createFolder(activity, dir, created -> {
            try {
                ensureFolderMarker(created);
                refreshNavigation();
                changed.run();
            } catch (IOException e) {
                created.delete();
                SketchwareUtil.toastError(activity.getString(R.string.manager_folder_create_failed));
            }
        });
    }

    public boolean goUp() {
        if (current.isEmpty()) return false;
        int slash = current.lastIndexOf('/');
        changeFolder(slash < 0 ? "" : current.substring(0, slash));
        return true;
    }

    private void changeFolder(String folder) {
        if (!isFolderSafe(folder)) return;
        current = folder;
        refreshNavigation();
        onFolderChanged.accept(folder);
    }

    private void refreshNavigation() {
        navigation.removeAllViews();
        int padding = (int) (12 * activity.getResources().getDisplayMetrics().density);
        TextView title = new TextView(activity);
        title.setPadding(padding, padding, padding, 0);
        title.setText(activity.getString(R.string.manager_folder_current, current.isEmpty() ? "/" : "/" + current));
        navigation.addView(title);
        HorizontalScrollView scroll = new HorizontalScrollView(activity);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout buttons = new LinearLayout(activity);
        scroll.addView(buttons);
        if (!current.isEmpty()) {
            Button parent = new Button(activity);
            parent.setText(".. ");
            parent.setOnClickListener(v -> {
                goUp();
            });
            buttons.addView(parent);
        }
        File dir = current.isEmpty() ? root : new File(root, current);
        File[] children = dir.listFiles(File::isDirectory);
        if (children != null) {
            Arrays.sort(children, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
            for (File child : children) {
                String next = current.isEmpty() ? child.getName() : current + "/" + child.getName();
                if (!isFolderSafe(next)) continue;
                Button button = new Button(activity);
                button.setText("📁 " + child.getName());
                button.setOnClickListener(v -> changeFolder(next));
                buttons.addView(button);
            }
        }
        navigation.addView(scroll);
    }

    private void load() {
        File index = new File(root, INDEX_FILE);
        if (!index.isFile()) return;
        try (FileInputStream in = new FileInputStream(index)) {
            if (index.length() > 2 * 1024 * 1024) return;
            byte[] bytes = new byte[(int) index.length()];
            int count = 0, n;
            while (count < bytes.length && (n = in.read(bytes, count, bytes.length - count)) > 0) count += n;
            JSONObject json = new JSONObject(new String(bytes, 0, count, StandardCharsets.UTF_8));
            java.util.Iterator<String> keys = json.keys();
            while (keys.hasNext()) {
                String name = keys.next();
                String folder = json.optString(name, "");
                if (isFolderSafe(folder) && !folder.isEmpty()) folders.put(name, folder);
            }
        } catch (Exception e) {
            SketchwareUtil.toastError(activity.getString(R.string.manager_folder_index_error));
        }
    }

    private boolean save() {
        File tmp = new File(root, INDEX_FILE + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(new JSONObject(folders).toString().getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
            if (!tmp.renameTo(new File(root, INDEX_FILE))) throw new IOException("Cannot save folder index");
            return true;
        } catch (Exception e) {
            tmp.delete();
            return false;
        }
    }

    public void importFolder(ArrayList<ProjectResourceBean> beans, Runnable refresh) {
        FilePickerOptions options = new FilePickerOptions();
        options.setSelectionMode(SelectionMode.FOLDER);
        options.setMultipleSelection(false);
        options.setTitle(activity.getString(R.string.file_manager_import_folder));
        FilePickerCallback callback = new FilePickerCallback() {
            @Override public void onFilesSelected(@NotNull List<? extends File> files) {
                if (files.isEmpty()) return;
                File source = files.get(0);
                File parent = current.isEmpty() ? root : new File(root, current);
                File destination = new File(parent, source.getName());
                if (!source.isDirectory() || !safeFolderName(source.getName()) || destination.exists() || !isFolderSafe(current)) {
                    SketchwareUtil.toastError(activity.getString(R.string.manager_import_some_failed));
                    return;
                }
                Set<String> names = new HashSet<>();
                for (ProjectResourceBean bean : beans) names.add(bean.resName.toLowerCase(Locale.ROOT));
                names.add("app_icon");
                String prefix = current.isEmpty() ? source.getName() : current + "/" + source.getName();
                androidx.appcompat.app.AlertDialog progress = new MaterialAlertDialogBuilder(activity)
                        .setMessage(R.string.sketchub_loading).setCancelable(false).show();
                ExecutorService executor = Executors.newSingleThreadExecutor();
                executor.execute(() -> {
                    ArrayList<ProjectResourceBean> imported = new ArrayList<>();
                    ArrayList<File> copies = new ArrayList<>();
                    Map<String, String> assigned = new HashMap<>();
                    boolean ok = false;
                    int[] stats = { 0, 0, 0 }; // entries, skipped, renamed
                    boolean[] created = { false };
                    try {
                        String sourcePath = source.getCanonicalPath();
                        String destinationPath = destination.getCanonicalPath();
                        if (destinationPath.startsWith(sourcePath + File.separator)) throw new IOException("Invalid destination");
                        importTree(source, sourcePath, destination, prefix, names, imported, copies, assigned, created, 0, stats);
                        ok = true;
                    } catch (Exception ignored) { }
                    boolean success = ok;
                    activity.runOnUiThread(() -> {
                        progress.dismiss();
                        if (!success || activity.isFinishing() || activity.isDestroyed()) {
                            for (File file : copies) file.delete();
                            if (created[0]) FileUtil.deleteFile(destination.getAbsolutePath());
                            if (!activity.isFinishing() && !activity.isDestroyed())
                                SketchwareUtil.toastError(activity.getString(R.string.manager_import_some_failed));
                        } else {
                            Map<String, String> previous = new HashMap<>(folders);
                            folders.putAll(assigned);
                            if (!save()) {
                                folders.clear();
                                folders.putAll(previous);
                                for (File file : copies) file.delete();
                                if (created[0]) FileUtil.deleteFile(destination.getAbsolutePath());
                                SketchwareUtil.toastError(activity.getString(R.string.manager_folder_index_error));
                                return;
                            }
                            beans.addAll(imported);
                            refreshNavigation();
                            refresh.run();
                            if (imported.isEmpty()) SketchwareUtil.toast(activity.getString(R.string.manager_no_supported_resources));
                            else if (stats[1] > 0 || stats[2] > 0) SketchwareUtil.toast(activity.getString(R.string.manager_import_adjusted));
                        }
                    });
                    executor.shutdown();
                });
            }
        };
        new FilePickerDialogFragment(options, callback).show(activity.getSupportFragmentManager(), "resourceFolderPicker");
    }

    private static void ensureFolderMarker(File folder) throws IOException {
        File marker = new File(folder, FOLDER_MARKER);
        if (!marker.isFile() && !marker.createNewFile()) throw new IOException("Cannot preserve folder");
    }

    private static boolean safeFolderName(String name) {
        return name != null && !name.isEmpty() && !name.equals(".") && !name.equals("..")
                && !name.contains("/") && !name.contains("\\");
    }

    private void importTree(File source, String sourceRoot, File destination, String relative, Set<String> names,
                            List<ProjectResourceBean> imported, List<File> copies, Map<String, String> assigned,
                            boolean[] created, int depth, int[] count) throws IOException {
        if (depth > 64 || !safeFolderName(source.getName())) throw new IOException("Invalid folder");
        String canonical = source.getCanonicalPath();
        if (!canonical.equals(sourceRoot) && !canonical.startsWith(sourceRoot + File.separator)) throw new IOException("Invalid source");
        if (Files.isSymbolicLink(source.toPath())) throw new IOException("Symlinks not supported");
        if (!destination.mkdir()) throw new IOException("Cannot create folder");
        if (canonical.equals(sourceRoot)) created[0] = true;
        ensureFolderMarker(destination);
        File[] files = source.listFiles();
        if (files == null) throw new IOException("Cannot read folder");
        Arrays.sort(files, (a,b) -> a.getName().compareToIgnoreCase(b.getName()));
        for (File f : files) {
            if (++count[0] > 10000) throw new IOException("Too many resources");
            if (f.isDirectory()) {
                importTree(f, sourceRoot, new File(destination, f.getName()), relative + "/" + f.getName(), names, imported, copies, assigned, created, depth + 1, count);
                continue;
            }
            if (!f.isFile()) continue;
            if (Files.isSymbolicLink(f.toPath()) || !f.getCanonicalPath().startsWith(sourceRoot + File.separator))
                throw new IOException("Symlinks not supported");
            String filename = f.getName();
            int dot = filename.lastIndexOf('.');
            if (dot <= 0) { if (!filename.equals(FOLDER_MARKER)) count[1]++; continue; }
            String extension = filename.substring(dot).toLowerCase(Locale.ROOT);
            if (fonts ? !extension.equals(".ttf") : !Arrays.asList(".mp3", ".wav", ".ogg", ".m4a", ".aac", ".flac").contains(extension)) { count[1]++; continue; }
            String base = filename.substring(0, dot).toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]", "_");
            if (base.length() < 3 || !Character.isLetter(base.charAt(0))) base = "resource_" + base;
            if (base.length() > 60) base = base.substring(0, 60);
            if (base.equals("default_image") || base.equals("none") || Arrays.asList(uq.b).contains(base)) base = "resource_" + base;
            if (base.length() > 60) base = base.substring(0, 60);
            String name = base;
            int i = 2;
            while (names.contains(name) || new File(root, name + extension).exists()) name = base + "_" + i++;
            if (!name.equals(filename.substring(0, dot))) count[2]++;
            names.add(name);
            File canonicalFile = new File(root, name + extension);
            File mirror = new File(destination, name + extension);
            if (!canonicalFile.createNewFile()) throw new IOException("Resource already exists");
            copies.add(canonicalFile);
            FileUtil.copyDirectory(f, canonicalFile);
            FileUtil.copyDirectory(f, mirror);
            ProjectResourceBean bean = new ProjectResourceBean(ProjectResourceBean.PROJECT_RES_TYPE_FILE, name, name + extension);
            imported.add(bean);
            assigned.put(name, relative);
        }
    }
}
