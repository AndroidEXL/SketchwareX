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

        findViewById(R.id.settingsButton).setOnClickListener(v -> showLevelsSheet());
        findViewById(R.id.selectAppsButton).setOnClickListener(v -> showAppsSheet());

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
    protected void onDestroy() {
        super.onDestroy();
        manager.removeListener(this);
        Shizuku.removeRequestPermissionResultListener(permissionResultListener);
    }

    // ---------------------------------------------------------------- Shizuku / status

    private void syncShizukuState() {
        boolean granted = false;
        try {
            granted = Shizuku.pingBinder()
                    && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable ignored) {
            granted = false;
        }
        manager.setShizukuGranted(granted);

        if (granted && !manager.isRunning()) {
            try {
                startForegroundService(new Intent(this, LogCatService.class));
            } catch (Exception ignored) {
            }
        }
    }

    private void handlePermissionResult(boolean granted) {
        manager.setShizukuGranted(granted);
        if (granted) {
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
        boolean granted;
        try {
            granted = Shizuku.pingBinder()
                    && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            granted = false;
        }
        if (!granted) {
            try {
                Shizuku.requestPermission(REQUEST_CODE_SHIZUKU);
                return;
            } catch (Throwable t) {
                Toast.makeText(this, Helper.getResString(R.string.logcat_shizuku_missing),
                        Toast.LENGTH_LONG).show();
                return;
            }
        }
        // Granted: toggle the reader service
        if (manager.isRunning()) {
            stopService(new Intent(this, LogCatService.class));
            manager.setRunning(false);
        } else {
            startForegroundService(new Intent(this, LogCatService.class));
        }
    }

    @SuppressLint("SetTextI18n")
    private void updateStatusDot() {
        boolean active = manager.isActive();
        GradientDrawable dot = new GradientDrawable();
        dot.setShape(GradientDrawable.OVAL);
        dot.setSize(dp(14), dp(14));
        dot.setColor(ContextCompat.getColor(this,
                active ? android.R.color.holo_green_light : android.R.color.holo_red_light));
        statusDot.setBackground(dot);
        statusDot.setContentDescription(getString(active
                ? R.string.logcat_status_active
                : R.string.logcat_status_inactive));
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    // ---------------------------------------------------------------- manager callbacks

    @Override
    public void onEntriesChanged() {
        applyFilters();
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

    /** Level filter: خطأ / تحذير / طبيعي. */
    private void showLevelsSheet() {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        View view = getLayoutInflater().inflate(R.layout.bottom_sheet_logcat_levels, null, false);

        ImageView errorCheck = view.findViewById(R.id.checkError);
        ImageView warningCheck = view.findViewById(R.id.checkWarning);
        ImageView normalCheck = view.findViewById(R.id.checkNormal);

        setChecked(errorCheck, LogCatPrefs.isErrorEnabled(this));
        setChecked(warningCheck, LogCatPrefs.isWarningEnabled(this));
        setChecked(normalCheck, LogCatPrefs.isNormalEnabled(this));

        View.OnClickListener toggle = v -> {
            ImageView check = (ImageView) v.getTag() instanceof ImageView
                    ? (ImageView) v.getTag() : (ImageView) v;
            setChecked(check, !isChecked(check));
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

        view.findViewById(R.id.saveButton).setOnClickListener(v -> {
            LogCatPrefs.setLevels(this,
                    isChecked(errorCheck), isChecked(warningCheck), isChecked(normalCheck));
            applyFilters();
            dialog.dismiss();
        });

        dialog.setContentView(view);
        dialog.show();
    }

    private boolean isChecked(ImageView check) {
        return check.getTag() != null && (boolean) check.getTag();
    }

    private void setChecked(ImageView check, boolean checked) {
        check.setTag(checked);
        check.setImageResource(checked
                ? android.R.drawable.checkbox_on_background
                : android.R.drawable.checkbox_off_background);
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
                ImageView check = row.findViewById(R.id.appCheck);
                setChecked(check, checked.contains(pkg));
                row.setOnClickListener(v -> {
                    if (checked.contains(pkg)) {
                        checked.remove(pkg);
                        setChecked(check, false);
                    } else {
                        checked.add(pkg);
                        setChecked(check, true);
                    }
                });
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
