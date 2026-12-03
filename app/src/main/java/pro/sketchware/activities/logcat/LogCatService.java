package pro.sketchware.activities.logcat;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import pro.sketchware.R;
import pro.sketchware.logcat.IShellService;
import rikka.shizuku.Shizuku;

/**
 * Foreground service that binds a Shizuku user service and streams logcat.
 * - maps pids to packages via a periodic `ps -A` snapshot,
 * - feeds parsed entries into {@link LogCatManager},
 * - posts a notification when a USER (non-system) app logs an error;
 *   tapping it opens {@link LogCatActivity} focused on that package.
 */
public class LogCatService extends Service {

    private static final String CHANNEL_STATUS = "logcat_status";
    private static final String CHANNEL_ERRORS = "logcat_errors";
    private static final int NOTIFICATION_ID_STATUS = 30001;
    private static final long ERROR_NOTIFY_THROTTLE_MS = 30000;
    private static final long PS_REFRESH_MS = 30000;

    private static final Pattern LOG_LINE = Pattern.compile(
            "^(\\d{2}-\\d{2}\\s+\\d{2}:\\d{2}:\\d{2}\\.\\d+)\\s+([VDIWEF])/([^\\s(]+)\\(\\s*(\\d+)\\): (.*)$");

    /** Shared time parser - SimpleDateFormat construction per line was a major GC churn source. */
    private static final java.text.SimpleDateFormat TIME_FORMAT =
            new java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS", java.util.Locale.US);
    private static final Pattern LOG_LINE_LEGACY = Pattern.compile(
            "^([VDIWEF])/([^\\s(]+)\\(\\s*(\\d+)\\): (.*)$");

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable psRefresh = this::refreshPidMap;

    private IShellService shellService;
    private Shizuku.UserServiceArgs userServiceArgs;
    private volatile boolean readerActive;
    private Thread readerThread;
    private ParcelFileDescriptor logcatPipe;
    private Process localProcess;
    private final Runnable fallbackCheck = this::startLocalReaderIfIdle;
    private final Map<String, Long> lastErrorNotify = new HashMap<>();
    private final Map<String, Boolean> systemAppCache = new HashMap<>();
    private volatile boolean notifyingEnabled = true;

    private final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            if (binder != null && binder.pingBinder()) {
                shellService = IShellService.Stub.asInterface(binder);
                startReading();
            }
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            shellService = null;
            stopReading();
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        createChannels();
        startForeground(NOTIFICATION_ID_STATUS, buildStatusNotification(
                getString(R.string.logcat_service_starting)));
        userServiceArgs = new Shizuku.UserServiceArgs(
                new ComponentName(getPackageName(), ShellService.class.getName()))
                .daemon(false)
                .processNameSuffix("logcatshell")
                .debuggable(false)
                .version(1);
        LogCatManager.get().setRunning(true);
        try {
            Shizuku.bindUserService(userServiceArgs, connection);
            // If Shizuku never connects, switch to reading our own logs.
            main.postDelayed(fallbackCheck, 2500);
        } catch (Exception e) {
            startLocalReader();
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && intent.getBooleanExtra("stop", false)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        main.removeCallbacks(fallbackCheck);
        stopReading();
        if (userServiceArgs != null) {
            try {
                Shizuku.unbindUserService(userServiceArgs, connection, true);
            } catch (Exception ignored) {
            }
        }
        LogCatManager.get().setRunning(false);
        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // ---------------------------------------------------------------- reading

    /** Stops the reader thread and closes the logcat pipe. */
    private void stopReading() {
        readerActive = false;
        main.removeCallbacks(psRefresh);
        if (logcatPipe != null) {
            try {
                logcatPipe.close();
            } catch (IOException ignored) {
            }
            logcatPipe = null;
        }
        if (localProcess != null) {
            localProcess.destroy();
            localProcess = null;
        }
        LogCatManager.get().setLocalMode(false);
    }

    private void startReading() {
        if (readerActive) {
            if (localProcess != null) {
                // Shizuku arrived late: upgrade from local mode to full system logs.
                stopReading();
                LogCatManager.get().setRunning(true);
            } else {
                return;
            }
        }
        if (shellService == null) return;
        executor.execute(() -> {
            try {
                refreshPidMapInternal();
                logcatPipe = shellService.exec(new String[]{"logcat", "-v", "time"});
                readerActive = true;
                main.post(psRefresh);
                readLoop(new ParcelFileDescriptor.AutoCloseInputStream(logcatPipe));
            } catch (Exception e) {
                readerActive = false;
                updateStatusNotification(getString(R.string.logcat_service_failed, e.getMessage()));
            }
        });
    }

    /** Fallback when Shizuku is unavailable: read this app's own logs (no permission). */
    private void startLocalReaderIfIdle() {
        if (shellService == null && !readerActive) {
            startLocalReader();
        }
    }

    private void startLocalReader() {
        if (readerActive) return;
        // claim the reader slot SYNCHRONOUSLY so the Shizuku path cannot start
        // a second reader while this one is still spawning
        readerActive = true;
        LogCatManager.get().setLocalMode(true);
        updateStatusNotification(getString(R.string.logcat_service_local));
        // fork/exec AND the blocking read loop must never run on the main
        // thread - doing so froze the whole app and caused the
        // "ANR ... executing service LogCatService"
        executor.execute(() -> {
            try {
                localProcess = Runtime.getRuntime().exec(
                        new String[]{"logcat", "-v", "time", "--pid=" + android.os.Process.myPid()});
                readLoop(localProcess.getInputStream());
            } catch (Exception e) {
                readerActive = false;
                updateStatusNotification(getString(R.string.logcat_service_failed, e.getMessage()));
            }
        });
    }

    private void readLoop(java.io.InputStream input) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(input))) {
            String line;
            while (readerActive && (line = reader.readLine()) != null) {
                LogEntry entry = parseLine(line);
                if (entry == null) continue;

                entry.packageName = LogCatManager.get().isLocalMode()
                        ? getPackageName()
                        : LogCatManager.get().packageForPid(entry.pid);
                LogCatManager.get().addEntry(entry);
                maybeNotifyError(entry);
            }
        } catch (IOException ignored) {
            // stream closed when service destroyed
        } finally {
            readerActive = false;
            main.removeCallbacks(psRefresh);
        }
    }

    private LogEntry parseLine(String line) {
        Matcher matcher = LOG_LINE.matcher(line);
        LogEntry entry = new LogEntry();
        if (matcher.find()) {
            try {
                entry.timestamp = TIME_FORMAT.parse(matcher.group(1)).getTime();
            } catch (Exception e) {
                entry.timestamp = System.currentTimeMillis();
            }
            entry.level = matcher.group(2).charAt(0);
            entry.tag = matcher.group(3);
            entry.pid = Integer.parseInt(matcher.group(4));
            entry.message = matcher.group(5);
        } else {
            matcher = LOG_LINE_LEGACY.matcher(line);
            if (!matcher.find()) return null;
            entry.timestamp = System.currentTimeMillis();
            entry.level = matcher.group(1).charAt(0);
            entry.tag = matcher.group(2);
            entry.pid = Integer.parseInt(matcher.group(3));
            entry.message = matcher.group(4);
        }
        entry.full = line;
        return entry;
    }

    // ---------------------------------------------------------------- pid map

    private void refreshPidMap() {
        executor.execute(this::refreshPidMapInternal);
    }

    private void refreshPidMapInternal() {
        if (shellService == null) return;
        try {
            ParcelFileDescriptor pipe = shellService.exec(new String[]{"ps", "-A"});
            Map<Integer, String> map = new HashMap<>();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(new ParcelFileDescriptor.AutoCloseInputStream(pipe)))) {
                String line;
                boolean header = true;
                while ((line = reader.readLine()) != null) {
                    if (header) {
                        header = false;
                        continue;
                    }
                    String[] columns = line.trim().split("\\s+");
                    if (columns.length < 2) continue;
                    try {
                        int pid = Integer.parseInt(columns[1]);
                        map.put(pid, columns[columns.length - 1]);
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            if (!map.isEmpty()) {
                LogCatManager.get().setPidPackages(map);
            }
        } catch (Exception ignored) {
        }
    }

    // ---------------------------------------------------------------- notifications

    private void maybeNotifyError(LogEntry entry) {
        if (entry.level != LogEntry.LEVEL_ERROR) return;
        if (!notifyingEnabled) return;

        String packageName = entry.packageName;
        if ("unknown".equals(packageName)) return;
        // never notify about our own logs: harmless framework/ColorOS warnings
        // (e.g. "No package ID xx found for ID 0x...") would otherwise pop up
        // as scary "Error in Sketchware Pro" notifications on the home screen.
        // The LogCat page still shows everything.
        if (getPackageName().equals(packageName)) return;
        if (!isUserApp(packageName)) return;

        Set<String> selected = LogCatPrefs.loadSelectedPackages(this);
        if (!selected.isEmpty() && !selected.contains(packageName)) return;

        long now = System.currentTimeMillis();
        Long last = lastErrorNotify.get(packageName);
        if (last != null && now - last < ERROR_NOTIFY_THROTTLE_MS) return;
        lastErrorNotify.put(packageName, now);

        String appName = appLabel(packageName);
        Intent open = new Intent(this, LogCatActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        open.putExtra("open_package", packageName);
        PendingIntent pending = PendingIntent.getActivity(this,
                packageName.hashCode(), open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification notification = new NotificationCompat.Builder(this, CHANNEL_ERRORS)
                .setSmallIcon(R.drawable.ic_mtrl_terminal)
                .setContentTitle(getString(R.string.logcat_error_notification_title, appName))
                .setContentText(entry.tag + ": " + entry.message)
                .setStyle(new NotificationCompat.BigTextStyle()
                        .bigText(entry.tag + ": " + entry.message))
                .setContentIntent(pending)
                .setAutoCancel(true)
                .build();
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.notify(("error_" + packageName).hashCode(), notification);
    }

    private boolean isUserApp(String packageName) {
        Boolean cached = systemAppCache.get(packageName);
        if (cached != null) return !cached;
        boolean system = false;
        try {
            ApplicationInfo info = getPackageManager().getApplicationInfo(packageName, 0);
            system = (info.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                    || (info.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0;
        } catch (Exception e) {
            // processes without an installed app entry (e.g. system daemons) act as system
            system = true;
        }
        systemAppCache.put(packageName, system);
        return !system;
    }

    private String appLabel(String packageName) {
        try {
            return String.valueOf(getPackageManager().getApplicationLabel(
                    getPackageManager().getApplicationInfo(packageName, 0)));
        } catch (Exception e) {
            return packageName;
        }
    }

    // ---------------------------------------------------------------- status notification

    private Notification buildStatusNotification(String text) {
        Intent open = new Intent(this, LogCatActivity.class);
        PendingIntent pending = PendingIntent.getActivity(this, 1, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new NotificationCompat.Builder(this, CHANNEL_STATUS)
                .setSmallIcon(R.drawable.ic_mtrl_terminal)
                .setContentTitle(getString(R.string.logcat_service_title))
                .setContentText(text)
                .setOngoing(true)
                .setContentIntent(pending)
                .build();
    }

    private void updateStatusNotification(String text) {
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.notify(NOTIFICATION_ID_STATUS, buildStatusNotification(text));
    }

    private void createChannels() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        NotificationChannel status = new NotificationChannel(CHANNEL_STATUS,
                getString(R.string.logcat_channel_status), NotificationManager.IMPORTANCE_LOW);
        manager.createNotificationChannel(status);

        NotificationChannel errors = new NotificationChannel(CHANNEL_ERRORS,
                getString(R.string.logcat_channel_errors), NotificationManager.IMPORTANCE_HIGH);
        errors.enableVibration(true);
        manager.createNotificationChannel(errors);
    }
}
