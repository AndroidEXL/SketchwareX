package pro.sketchware.utility;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import pro.sketchware.R;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.entity.pm.InstallResult;

/**
 * Installs an APK into the NewBlackbox virtual engine and launches it there.
 * All engine calls happen on a worker thread; results surface as toasts.
 */
public final class EmulatorLauncher {

    private static final int USER_ID = 0;

    private EmulatorLauncher() {
    }

    /**
     * Installs the APK at apkPath into the engine and, on success, launches it.
     * Must be called from the main thread; work is dispatched internally.
     */
    public static void installAndLaunch(Context context, String apkPath) {
        Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            try {
                InstallResult result = BlackBoxCore.get()
                        .installPackageAsUser(new java.io.File(apkPath), USER_ID);
                main.post(() -> {
                    if (result != null && result.success) {
                        SketchwareUtil.toast(context.getString(
                                R.string.emulator_installed, result.packageName));
                        launch(context, result.packageName, main);
                    } else {
                        SketchwareUtil.toast(context.getString(R.string.emulator_install_failed,
                                result == null ? "?" : result.msg));
                    }
                });
            } catch (Exception e) {
                main.post(() -> SketchwareUtil.toast(context.getString(
                        R.string.emulator_install_failed, e.getMessage())));
            }
        }, "emulator-install").start();
    }

    private static void launch(Context context, String packageName, Handler main) {
        new Thread(() -> {
            try {
                boolean ok = BlackBoxCore.get().launchApk(packageName, USER_ID);
                if (!ok) {
                    main.post(() -> SketchwareUtil.toast(
                            context.getString(R.string.emulator_launch_failed)));
                }
            } catch (Exception e) {
                main.post(() -> SketchwareUtil.toast(
                        context.getString(R.string.emulator_launch_failed)));
            }
        }, "emulator-launch").start();
    }
}
