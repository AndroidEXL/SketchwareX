package pro.sketchware;

import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Process;
import android.util.Log;
import android.widget.Toast;

import androidx.annotation.NonNull;

import com.besome.sketch.tools.CollectErrorActivity;

import pro.sketchware.utility.AnalyticsHelper;
import pro.sketchware.utility.FileUtil;
import pro.sketchware.utility.LanguageManager;
import pro.sketchware.utility.SketchwareUtil;
import pro.sketchware.utility.theme.ThemeManager;

public class SketchApplication extends Application {
    private static final String SHRINKER_PREFS = "shrinker_failure";
    private static final String PREF_ENGINE = "engine";
    private static final String PREF_PATH = "path";
    private static Context mApplicationContext;
    private static volatile String runningShrinker;

    public static Context getContext() {
        return mApplicationContext;
    }

    /** Non-null only while R8/ProGuard runs, so an OOM there is reported as a skipped shrinker. */
    public static void setRunningShrinker(String engine) {
        runningShrinker = engine;
    }

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(LanguageManager.wrap(base));
        initBlackBoxEngine(base);
    }

    /**
     * Boots the NewBlackbox virtual engine (used by Run With Emulator).
     * Kept fail-safe: an engine crash must never take the host app down.
     */
    private void initBlackBoxEngine(Context base) {
        try {
            top.niunaijun.blackbox.BlackBoxCore.get().doAttachBaseContext(base,
                    new top.niunaijun.blackbox.app.configuration.ClientConfiguration() {
                        @Override
                        public String getHostPackageName() {
                            return base.getPackageName();
                        }

                        @Override
                        public boolean isEnableDaemonService() {
                            return true;
                        }
                    });
        } catch (Throwable t) {
            Log.e("SketchApplication", "BlackBox engine init failed", t);
        }
    }

    @Override
    public void onCreate() {
        mApplicationContext = getApplicationContext();
        SharedPreferences prefs = getSharedPreferences(SHRINKER_PREFS, MODE_PRIVATE);
        String engine = prefs.getString(PREF_ENGINE, null);
        String path = prefs.getString(PREF_PATH, null);
        if (engine != null && path != null) {
            prefs.edit().clear().apply();
            SketchwareUtil.toast(getString("R8".equals(engine)
                    ? R.string.shrinker_skipped_r8 : R.string.shrinker_skipped_proguard, path),
                    Toast.LENGTH_LONG);
        }

        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(@NonNull Thread thread, @NonNull Throwable throwable) {
                String activeShrinker = runningShrinker;
                boolean deferred = false;
                if (throwable instanceof OutOfMemoryError && activeShrinker != null) {
                    /* The heap can run out on the main thread while the shrinker is still
                     * working. Save a small log and defer the toast to the next launch
                     * instead of showing the full crash dialog. */
                    try {
                        String path = FileUtil.getExternalStorageDir() + "/.sketchware/shrinker_crash.log";
                        FileUtil.writeFile(path, activeShrinker
                                + " failed on this device (OutOfMemoryError)\n" + throwable.getMessage());
                        deferred = getSharedPreferences(SHRINKER_PREFS, MODE_PRIVATE).edit()
                                .putString(PREF_ENGINE, activeShrinker)
                                .putString(PREF_PATH, path).commit();
                    } catch (Throwable ignored) {
                    }
                }
                if (!deferred) {
                    Intent intent = new Intent(getApplicationContext(), CollectErrorActivity.class);
                    intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
                    intent.putExtra("error", Log.getStackTraceString(throwable));
                    startActivity(intent);
                }
                Process.killProcess(Process.myPid());
                System.exit(1);
            }
        });
        super.onCreate();
        ThemeManager.applyTheme(this, ThemeManager.getCurrentTheme(this));
        LanguageManager.applyLanguage(this);
        AnalyticsHelper.logDeviceAbi(this);
        initUbuntuTerminal();
        initBlackBoxEngineOnCreate();
    }

    /**
     * UbuntuTerminal integration: starts the dapi bridge as early as possible -
     * before any activity or service exists - so that not even the most aggressive
     * OEM service killer (ColorOS et al.) can leave a running terminal without the
     * bridge. Also removes stale format images that storage cleaners could misread
     * as enormous app data (v1.29+ behavior, merged from UbuntuApp).
     */
    /** Second engine boot phase - called once the app is fully created. */
    private void initBlackBoxEngineOnCreate() {
        try {
            top.niunaijun.blackbox.BlackBoxCore.get().doCreate();
        } catch (Throwable t) {
            Log.e("SketchApplication", "BlackBox engine startup failed", t);
        }
    }

    private void initUbuntuTerminal() {
        try {
            com.example.ubuntuterminal.AndroidApiBridge.start(this);
            java.io.File stale = new java.io.File(getCacheDir(), "fmt/fmt.img");
            if (stale.isFile() && System.currentTimeMillis() - stale.lastModified() > 30 * 60 * 1000L) {
                stale.delete();
            }
            new java.io.File(com.example.ubuntuterminal.setup.Installer.rootfsDir(this), "tmp/fmt.img").delete();
        } catch (Throwable ignored) {
        }
    }
}
