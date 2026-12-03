package pro.sketchware.activities.logcat;

import android.os.Handler;
import android.os.Looper;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Shared in-memory state between {@link LogCatService} (producer) and
 * {@link LogCatActivity} (consumer): captured entries, pid→package mapping,
 * reader status and change listeners. Newest entries first.
 */
public final class LogCatManager {

    private static final int MAX_ENTRIES = 3000;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    public interface Listener {
        void onEntriesChanged();

        void onRunningChanged(boolean running);
    }

    private static final LogCatManager instance = new LogCatManager();

    public static LogCatManager get() {
        return instance;
    }

    private LogCatManager() {
    }

    private final ArrayDeque<LogEntry> entries = new ArrayDeque<>();
    private final Map<Integer, String> pidPackages = new HashMap<>();
    private final List<Listener> listeners = new ArrayList<>();
    private volatile boolean running;
    private volatile boolean shizukuGranted;
    private volatile boolean localMode;

    public synchronized void addEntry(LogEntry entry) {
        entries.addFirst(entry);
        while (entries.size() > MAX_ENTRIES) {
            entries.removeLast();
        }
        notifyEntries();
    }

    /** Returns a snapshot, newest first. */
    public synchronized List<LogEntry> getEntries() {
        return new ArrayList<>(entries);
    }

    public synchronized void clearEntries() {
        entries.clear();
        notifyEntries();
    }

    public synchronized void putPidPackage(int pid, String packageName) {
        pidPackages.put(pid, packageName);
    }

    public synchronized void setPidPackages(Map<Integer, String> map) {
        pidPackages.clear();
        pidPackages.putAll(map);
    }

    public synchronized String packageForPid(int pid) {
        String name = pidPackages.get(pid);
        return name == null ? "unknown" : name;
    }

    public void setRunning(boolean value) {
        if (running != value) {
            running = value;
            MAIN.post(() -> {
                for (Listener listener : snapshotListeners()) {
                    listener.onRunningChanged(value);
                }
            });
        }
    }

    public boolean isRunning() {
        return running;
    }

    public void setShizukuGranted(boolean value) {
        shizukuGranted = value;
    }

    /** True while the reader streams this app's own logs (Shizuku unavailable). */
    public boolean isLocalMode() {
        return localMode;
    }

    public void setLocalMode(boolean value) {
        localMode = value;
    }

    /** The logcat reader is streaming (Shizuku mode or local fallback). */
    public boolean isActive() {
        return running;
    }

    public void addListener(Listener listener) {
        synchronized (listeners) {
            listeners.add(listener);
        }
    }

    public void removeListener(Listener listener) {
        synchronized (listeners) {
            listeners.remove(listener);
        }
    }

    private List<Listener> snapshotListeners() {
        synchronized (listeners) {
            return new ArrayList<>(listeners);
        }
    }

    private void notifyEntries() {
        MAIN.post(() -> {
            for (Listener listener : snapshotListeners()) {
                listener.onEntriesChanged();
            }
        });
    }

    /** Unmodifiable view helper used by tests/UI. */
    public List<LogEntry> reversedEntries() {
        List<LogEntry> list = getEntries();
        Collections.reverse(list);
        return list;
    }
}
