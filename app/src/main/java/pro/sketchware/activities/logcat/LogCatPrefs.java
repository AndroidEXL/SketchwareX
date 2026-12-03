package pro.sketchware.activities.logcat;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.HashSet;
import java.util.Set;

/** Persisted LogCat filters: log levels shown + selected packages (empty = all). */
public final class LogCatPrefs {

    private static final String PREFS = "logcat_settings";
    public static final String KEY_LEVEL_ERROR = "level_error";
    public static final String KEY_LEVEL_WARNING = "level_warning";
    public static final String KEY_LEVEL_NORMAL = "level_normal";
    private static final String KEY_PACKAGES = "selected_packages";

    private LogCatPrefs() {
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static boolean isErrorEnabled(Context context) {
        return prefs(context).getBoolean(KEY_LEVEL_ERROR, true);
    }

    public static boolean isWarningEnabled(Context context) {
        return prefs(context).getBoolean(KEY_LEVEL_WARNING, true);
    }

    public static boolean isNormalEnabled(Context context) {
        return prefs(context).getBoolean(KEY_LEVEL_NORMAL, true);
    }

    public static void setLevels(Context context, boolean error, boolean warning, boolean normal) {
        prefs(context).edit()
                .putBoolean(KEY_LEVEL_ERROR, error)
                .putBoolean(KEY_LEVEL_WARNING, warning)
                .putBoolean(KEY_LEVEL_NORMAL, normal)
                .apply();
    }

    public static Set<String> loadSelectedPackages(Context context) {
        return new HashSet<>(prefs(context).getStringSet(KEY_PACKAGES, new HashSet<>()));
    }

    public static void saveSelectedPackages(Context context, Set<String> packages) {
        prefs(context).edit().putStringSet(KEY_PACKAGES, new HashSet<>(packages)).apply();
    }

    /** Does an entry pass the saved level filter? */
    public static boolean passesLevelFilter(Context context, LogEntry entry) {
        switch (entry.level) {
            case LogEntry.LEVEL_ERROR:
            case LogEntry.LEVEL_FATAL:
                return isErrorEnabled(context);
            case LogEntry.LEVEL_WARN:
                return isWarningEnabled(context);
            default:
                return isNormalEnabled(context);
        }
    }

    /** Does an entry pass the saved package filter (empty selection = all)? */
    public static boolean passesPackageFilter(Context context, LogEntry entry) {
        Set<String> selected = loadSelectedPackages(context);
        if (selected.isEmpty()) return true;
        return selected.contains(entry.packageName);
    }
}
