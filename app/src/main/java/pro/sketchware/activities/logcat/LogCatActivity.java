package pro.sketchware.activities.logcat;

import android.annotation.SuppressLint;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.widget.SearchView;
import androidx.core.content.ContextCompat;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import mod.hey.studios.util.Helper;
import pro.sketchware.R;
import pro.sketchware.databinding.BottomSheetLogcatDetailBinding;
import pro.sketchware.databinding.ItemLogcatEntryBinding;
import pro.sketchware.utility.ThemeUtils;
import rikka.shizuku.Shizuku;

/**
 * LogCat Android screen. Header row: settings gear (left) opens the level-filter
 * bottom sheet, status dot (right) is green when Shizuku-empowered logcat is
 * streaming, red otherwise (tap it to grant). Below: app selector button,
 * search bar, and the log list (app name + log line; tap for full log + copy).
 */
public class LogCatActivity extends BaseAppCompatActivity implements LogCatManager.Listener {

    private static final int REQUEST_CODE_SHIZUKU = 4242;

    private final LogCatManager manager = LogCatManager.get();
    private final android.os.Handler mainHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final java.util.concurrent.ExecutorService shizukuExecutor =
            java.util.concurrent.Executors.newSingleThreadExecutor();
    private boolean filterScheduled;
    private final Runnable filterRunnable = this::applyFilters;
    private EntriesAdapter adapter;
    private final List<LogEntry> displayed = new ArrayList<>();
    private String searchQuery = "";
    private ImageView statusDot;
    private SearchView searchView;
    private boolean openedByNotification;

    private final Shizuku.OnRequestPermissionResultListener permissionResultListener =
            (requestCode, grantResult) -> {
                if (requestCode == REQUEST_CODE_SHIZUKU) {
                    handlePermissionResult(grantResult == PackageManager.PERMISSION_GRANTED);
                }
            };

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_logcat);

        MaterialToolbar toolbar = findViewById(R.id.topAppBar);
        toolbar.setNavigationOnClickListener(Helper.getBackPressedClickListener(this));

        statusDot = findViewById(R.id.statusDot);
        statusDot.setOnClickListener(v -> onStatusDotClicked());

        findViewById(R.id.settingsButton).setOnClickListener(v -> showSettingsSheet());

        searchView = findViewById(R.id.searchView);
        searchView.setOnQueryTextListener(new SearchView.OnQueryTextListener() {
            @Override
            public boolean onQueryTextSubmit(String query) {
                return false;
            }

            @Override
            public boolean onQueryTextChange(String newText) {
                searchQuery = newText == null ? "" : newText.trim();
                applyFilters();
                return true;
            }
        });

        ListView listView = findViewById(R.id.logListView);
        adapter = new EntriesAdapter();
        listView.setAdapter(adapter);
        listView.setOnItemClickListener((parent, view, position, id) ->
                showDetailSheet(displayed.get(position)));

        manager.addListener(this);

        Shizuku.addRequestPermissionResultListener(permissionResultListener);

        openedByNotification = getIntent() != null
                && getIntent().getStringExtra("open_package") != null;

        syncShizukuState();
        applyFilters();
        updateStatusDot();

        if (openedByNotification) {
            openPackageLog(getIntent().getStringExtra("open_package"));
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        String pkg = intent != null ? intent.getStringExtra("open_package") : null;
        if (pkg != null) {
            openPackageLog(pkg);
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        mainHandler.removeCallbacksAndMessages(null);
        shizukuExecutor.shutdownNow();
        manager.removeListener(this);
        Shizuku.removeRequestPermissionResultListener(permissionResultListener);
    }

    // ---------------------------------------------------------------- Shizuku / status

    private void syncShizukuState() {
        // pingBinder/checkSelfPermission are synchronous binder transactions into
        // the Shizuku server process - when that process is busy they block for
        // seconds. Never run them on the main thread.
        shizukuExecutor.execute(() -> {
            boolean granted = false;
            try {
                granted = Shizuku.pingBinder()
                        && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
            } catch (Throwable ignored) {
                granted = false;
            }
            boolean finalGranted = granted;
            manager.setShizukuGranted(granted);
            runOnUiThread(() -> {
                // Always try to stream: with Shizuku we get every system log,
                // without it the service reads this app's own logs (no permission).
                if (!manager.isRunning()) {
                    try {
                        startForegroundService(new Intent(this, LogCatService.class));
                    } catch (Exception ignored) {
                    }
                }
                updateStatusDot();
            });
        });
    }

    private void handlePermissionResult(boolean granted) {
        manager.setShizukuGranted(granted);
        if (granted) {
            // (Re)start so the reader upgrades from local mode to full Shizuku mode.
            stopService(new Intent(this, LogCatService.class));
            try {
                startForegroundService(new Intent(this, LogCatService.class));
            } catch (Exception ignored) {
            }
        } else {
            Toast.makeText(this, Helper.getResString(R.string.logcat_permission_denied),
                    Toast.LENGTH_SHORT).show();
        }
        updateStatusDot();
    }

    private void onStatusDotClicked() {
        shizukuExecutor.execute(() -> {
            boolean checkResult;
            try {
                checkResult = Shizuku.pingBinder()
                        && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
            } catch (Throwable t) {
                checkResult = false;
            }
            final boolean granted = checkResult;
            runOnUiThread(() -> {
                if (!granted) {
                    try {
                        Shizuku.requestPermission(REQUEST_CODE_SHIZUKU);
                    } catch (Throwable t) {
                        Toast.makeText(this, Helper.getResString(R.string.logcat_shizuku_missing),
                                Toast.LENGTH_LONG).show();
                    }
                    return;
                }
                // Granted: toggle the reader service
                if (manager.isRunning()) {
                    stopService(new Intent(this, LogCatService.class));
                    manager.setRunning(false);
                } else {
                    startForegroundService(new Intent(this, LogCatService.class));
                }
            });
        });
    }

    private void updateStatusDot() {
        boolean running = manager.isRunning();
        boolean local = running && manager.isLocalMode();
        GradientDrawable dot = new GradientDrawable();
        dot.setShape(GradientDrawable.OVAL);
        dot.setSize(dp(14), dp(14));
        dot.setColor(ContextCompat.getColor(this, running
                ? (local ? android.R.color.holo_orange_light : android.R.color.holo_green_light)
                : android.R.color.holo_red_light));
        statusDot.setBackground(dot);
        int message = running
                ? (local ? R.string.logcat_status_local : R.string.logcat_status_active)
                : R.string.logcat_status_inactive;
        statusDot.setContentDescription(getString(message));
        TextView statusLabel = findViewById(R.id.statusText);
        if (statusLabel != null) {
            statusLabel.setText(message);
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    // ---------------------------------------------------------------- manager callbacks

    @Override
    public void onEntriesChanged() {
        // logcat can emit hundreds of lines per second; coalesce repaints to
        // 4 per second so the main thread never drowns (was: full list copy +
        // notifyDataSetChanged per line -> ANR 'Input dispatching timed out')
        if (filterScheduled) {
            return;
        }
        filterScheduled = true;
        mainHandler.postDelayed(filterRunnable, 250);
    }

    @Override
    public void onRunningChanged(boolean running) {
        updateStatusDot();
    }

    // ---------------------------------------------------------------- filtering

    private void applyFilters() {
        displayed.clear();
        for (LogEntry entry : manager.getEntries()) {
            if (!LogCatPrefs.passesLevelFilter(this, entry)) continue;
            if (!LogCatPrefs.passesPackageFilter(this, entry)) continue;
            if (matchesSearch(entry)) {
                displayed.add(entry);
            }
        }
        adapter.notifyDataSetChanged();
        findViewById(R.id.emptyLayout).setVisibility(
                displayed.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private boolean matchesSearch(LogEntry entry) {
        if (searchQuery.isEmpty()) return true;
        String needle = searchQuery.toLowerCase(Locale.ROOT);
        String appName = appLabel(entry.packageName).toLowerCase(Locale.ROOT);
        return appName.contains(needle)
                || entry.packageName.toLowerCase(Locale.ROOT).contains(needle)
                || entry.message.toLowerCase(Locale.ROOT).contains(needle)
                || entry.tag.toLowerCase(Locale.ROOT).contains(needle);
    }

    private String appLabel(String packageName) {
        try {
            return String.valueOf(getPackageManager().getApplicationLabel(
                    getPackageManager().getApplicationInfo(packageName, 0)));
        } catch (Exception e) {
            return packageName;
        }
    }

    // ---------------------------------------------------------------- bottom sheets

    /**
     * Settings sheet: log levels with Material checkboxes (saved instantly) and
     * the app filter row that opens the app picker.
     */
    private void showSettingsSheet() {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        View view = getLayoutInflater().inflate(R.layout.bottom_sheet_logcat_levels, null, false);

        MaterialCheckBox errorCheck = view.findViewById(R.id.checkError);
        MaterialCheckBox warningCheck = view.findViewById(R.id.checkWarning);
        MaterialCheckBox normalCheck = view.findViewById(R.id.checkNormal);

        errorCheck.setChecked(LogCatPrefs.isErrorEnabled(this));
        warningCheck.setChecked(LogCatPrefs.isWarningEnabled(this));
        normalCheck.setChecked(LogCatPrefs.isNormalEnabled(this));

        View.OnClickListener toggle = v -> {
            MaterialCheckBox check = (MaterialCheckBox) v.getTag();
            check.setChecked(!check.isChecked());
        };
        View errorRow = view.findViewById(R.id.rowError);
        View warningRow = view.findViewById(R.id.rowWarning);
        View normalRow = view.findViewById(R.id.rowNormal);
        errorRow.setTag(errorCheck);
        warningRow.setTag(warningCheck);
        normalRow.setTag(normalCheck);
        errorRow.setOnClickListener(toggle);
        warningRow.setOnClickListener(toggle);
        normalRow.setOnClickListener(toggle);

        android.widget.CompoundButton.OnCheckedChangeListener persist =
                (button, checked) -> {
                    LogCatPrefs.setLevels(this, errorCheck.isChecked(),
                            warningCheck.isChecked(), normalCheck.isChecked());
                    applyFilters();
                };
        errorCheck.setOnCheckedChangeListener(persist);
        warningCheck.setOnCheckedChangeListener(persist);
        normalCheck.setOnCheckedChangeListener(persist);

        int selectedCount = LogCatPrefs.loadSelectedPackages(this).size();
        ((TextView) view.findViewById(R.id.appsFilterSummary)).setText(selectedCount == 0
                ? getString(R.string.logcat_select_apps_hint)
                : getString(R.string.logcat_apps_selected_count, selectedCount));
        view.findViewById(R.id.rowAppsFilter).setOnClickListener(v -> {
            dialog.dismiss();
            showAppsSheet();
        });

        dialog.setContentView(view);
        dialog.show();
    }

    /** App picker: installed apps with checkboxes; Save limits the shown log. */
    private void showAppsSheet() {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        View view = getLayoutInflater().inflate(R.layout.bottom_sheet_logcat_apps, null, false);
        ListView appsList = view.findViewById(R.id.appsListView);

        List<String> packages = new ArrayList<>();
        Map<String, String> labels = new HashMap<>();
        Map<String, android.graphics.drawable.Drawable> icons = new HashMap<>();
        PackageManager pm = getPackageManager();
        for (android.content.pm.ApplicationInfo info : pm.getInstalledApplications(0)) {
            String label = String.valueOf(pm.getApplicationLabel(info));
            packages.add(info.packageName);
            labels.put(info.packageName, label);
            icons.put(info.packageName, pm.getApplicationIcon(info));
        }
        packages.sort((a, b) -> labels.get(a).compareToIgnoreCase(labels.get(b)));

        Set<String> selected = LogCatPrefs.loadSelectedPackages(this);
        Set<String> checked = new java.util.HashSet<>(selected);

        appsList.setAdapter(new BaseAdapter() {
            @Override
            public int getCount() {
                return packages.size();
            }

            @Override
            public String getItem(int position) {
                return packages.get(position);
            }

            @Override
            public long getItemId(int position) {
                return position;
            }

            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                View row = convertView != null ? convertView
                        : getLayoutInflater().inflate(R.layout.item_logcat_app, parent, false);
                String pkg = getItem(position);
                ((android.widget.ImageView) row.findViewById(R.id.appIcon)).setImageDrawable(icons.get(pkg));
                ((TextView) row.findViewById(R.id.appName)).setText(labels.get(pkg));
                ((TextView) row.findViewById(R.id.appPackage)).setText(pkg);
                MaterialCheckBox check = row.findViewById(R.id.appCheck);
                check.setChecked(checked.contains(pkg));
                row.setOnClickListener(v -> check.toggle());
                return row;
            }
        });

        view.findViewById(R.id.saveButton).setOnClickListener(v -> {
            LogCatPrefs.saveSelectedPackages(this, checked);
            applyFilters();
            dialog.dismiss();
        });

        dialog.setContentView(view);
        dialog.show();
    }

    /** Full log of one entry: app name + icon + text + copy. */
    private void showDetailSheet(LogEntry entry) {
        BottomSheetLogcatDetailBinding binding =
                BottomSheetLogcatDetailBinding.inflate(getLayoutInflater());
        BottomSheetDialog dialog = new BottomSheetDialog(this);

        try {
            binding.appIcon.setImageDrawable(getPackageManager().getApplicationIcon(entry.packageName));
        } catch (Exception e) {
            binding.appIcon.setImageResource(R.drawable.ic_mtrl_terminal);
        }
        binding.appName.setText(appLabel(entry.packageName));
        binding.appPackage.setText(entry.packageName);
        binding.logText.setText(entry.full);

        binding.copyButton.setOnClickListener(v -> {
            ClipboardManager clipboard =
                    (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            clipboard.setPrimaryClip(ClipData.newPlainText("logcat", entry.full));
            Toast.makeText(this, Helper.getResString(R.string.logcat_copied), Toast.LENGTH_SHORT).show();
        });

        dialog.setContentView(binding.getRoot());
        dialog.show();
    }

    /** Opens a sheet with the full captured log of one package (notification tap). */
    private void openPackageLog(String packageName) {
        StringBuilder text = new StringBuilder();
        int count = 0;
        for (LogEntry entry : manager.getEntries()) {
            if (packageName.equals(entry.packageName)) {
                if (count > 0) text.append('\n');
                text.append(entry.full);
                count++;
                if (count >= 400) break;
            }
        }
        if (count == 0) {
            Toast.makeText(this, Helper.getResString(R.string.logcat_no_logs_for_app),
                    Toast.LENGTH_SHORT).show();
            return;
        }

        BottomSheetLogcatDetailBinding binding =
                BottomSheetLogcatDetailBinding.inflate(getLayoutInflater());
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        try {
            binding.appIcon.setImageDrawable(getPackageManager().getApplicationIcon(packageName));
        } catch (Exception e) {
            binding.appIcon.setImageResource(R.drawable.ic_mtrl_terminal);
        }
        binding.appName.setText(appLabel(packageName));
        binding.appPackage.setText(packageName);
        binding.logText.setText(text.toString());
        binding.copyButton.setOnClickListener(v -> {
            ClipboardManager clipboard =
                    (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            clipboard.setPrimaryClip(ClipData.newPlainText("logcat", text.toString()));
            Toast.makeText(this, Helper.getResString(R.string.logcat_copied), Toast.LENGTH_SHORT).show();
        });
        dialog.setContentView(binding.getRoot());
        dialog.show();
    }

    // ---------------------------------------------------------------- list adapter

    private class EntriesAdapter extends BaseAdapter {

        private final SimpleDateFormat timeFormat =
                new SimpleDateFormat("HH:mm:ss", Locale.US);

        @Override
        public int getCount() {
            return displayed.size();
        }

        @Override
        public LogEntry getItem(int position) {
            return displayed.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

    @SuppressLint("SetTextI18n")
    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        ItemLogcatEntryBinding binding;
        if (convertView != null && convertView.getTag() instanceof ItemLogcatEntryBinding) {
            binding = (ItemLogcatEntryBinding) convertView.getTag();
        } else {
            binding = ItemLogcatEntryBinding.inflate(getLayoutInflater(), parent, false);
            binding.getRoot().setTag(binding);
        }

        LogEntry entry = getItem(position);
        binding.levelBadge.setText(String.valueOf(entry.level));
        binding.levelBadge.setTextColor(ContextCompat.getColor(LogCatActivity.this, levelColor(entry.level)));
        binding.appName.setText(appLabel(entry.packageName));
        binding.logText.setText(entry.tag + ": " + entry.message);
        binding.logTime.setText(timeFormat.format(new Date(entry.timestamp)));
        return binding.getRoot();
    }

    private int levelColor(char level) {
        switch (level) {
            case LogEntry.LEVEL_ERROR:
            case LogEntry.LEVEL_FATAL:
                return android.R.color.holo_red_light;
            case LogEntry.LEVEL_WARN:
                return android.R.color.holo_orange_light;
            default:
                return android.R.color.darker_gray;
        }
    }
}
}
