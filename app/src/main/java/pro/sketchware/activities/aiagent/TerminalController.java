package pro.sketchware.activities.aiagent;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.Nullable;

import com.example.ubuntuterminal.setup.Installer;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalSessionClient;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Headless terminal owned by the Ai Agent. Boots the same PRoot/Ubuntu session the
 * UbuntuTerminal app uses (recipe copied from TerminalManager.buildSession) so the AI
 * sees a real persistent shell with apt/bash; falls back to the system shell when the
 * Ubuntu rootfs has not been installed yet.
 *
 * Commands are executed with a completion marker appended, so {@link #runCommand} can
 * block until the guest shell reports its exit code (or a timeout / kill happens).
 */
public class TerminalController implements TerminalSessionClient {

    public static class Result {
        public final String output;
        public final int exitCode;
        public final boolean killed;

        Result(String output, int exitCode, boolean killed) {
            this.output = output;
            this.exitCode = exitCode;
            this.killed = killed;
        }
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    @Nullable
    private TerminalSession session;
    private volatile boolean killed;
    /** True when the session runs inside the Ubuntu rootfs instead of the plain system shell. */
    private boolean ubuntu;

    /** Must be called from a background thread; boots the session asynchronously and waits. */
    public boolean ensureStarted(Context context) {
        if (session != null && session.isRunning()) return true;
        if (session != null) session = null; // old session finished
        killed = false;

        MAIN.post(() -> {
            try {
                session = buildSession(context);
            } catch (Exception ignored) {
                session = null;
            }
        });

        // The emulator needs a few main-thread loops to spawn; poll briefly.
        for (int i = 0; i < 100 && session == null; i++) {
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return session != null && session.isRunning();
    }

    /** Blocking command execution; call from a background thread only. */
    public Result runCommand(String command, long timeoutMs) {
        TerminalSession current = session;
        if (current == null || !current.isRunning()) {
            return new Result("terminal is not running", -1, false);
        }
        killed = false;
        String token = UUID.randomUUID().toString().substring(0, 8);
        String marker = "__AI_DONE_" + token + "_";
        String before = transcript();

        current.write(command + "; echo " + marker + "$?\n");

        long deadline = System.currentTimeMillis() + timeoutMs;
        Pattern done = Pattern.compile(Pattern.quote(marker) + "(\\d+)");
        while (System.currentTimeMillis() < deadline) {
            if (killed || !current.isRunning()) {
                return new Result(collectDelta(before, null), -1, true);
            }
            try {
                Thread.sleep(250);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return new Result(collectDelta(before, null), -1, true);
            }
            String now = transcript();
            if (now.length() > before.length()) {
                int searchFrom = Math.min(before.length(), now.length());
                Matcher matcher = done.matcher(now.substring(searchFrom));
                if (matcher.find()) {
                    int exit = Integer.parseInt(matcher.group(1));
                    return new Result(collectDelta(before, searchFrom + matcher.start()), exit, false);
                }
            }
        }
        return new Result(collectDelta(before, null), -1, true);
    }

    /** Streams the current terminal content (used to let the AI "see" the terminal). */
    public String transcript() {
        TerminalSession current = session;
        if (current == null || current.getEmulator() == null) return "";
        try {
            TerminalEmulator emulator = current.getEmulator();
            return emulator.getScreen().getTranscriptTextWithFullLinesJoined();
        } catch (Exception e) {
            return "";
        }
    }

    /** Writes raw keystrokes into the terminal (the AI "types" here). */
    public void write(String data) {
        TerminalSession current = session;
        if (current != null) current.write(data);
    }

    /** Stops everything: the agent loop, the running command and the terminal process. */
    public void stop() {
        killed = true;
        TerminalSession current = session;
        if (current != null) {
            MAIN.post(() -> {
                try {
                    current.write("\u0003"); // Ctrl-C to the running command first
                    current.finishIfRunning();
                } catch (Exception ignored) {
                }
            });
        }
        session = null;
    }

    public boolean isUbuntu() {
        return ubuntu;
    }

    public boolean isRunning() {
        return session != null && session.isRunning();
    }

    private String collectDelta(String before, Integer endBeforeMarker) {
        String now = transcript();
        if (now.length() < before.length()) return "";
        String delta = now.substring(before.length());
        int nl = delta.indexOf('\n');
        if (nl >= 0) delta = delta.substring(nl + 1); // drop the locally echoed command line
        if (endBeforeMarker != null) {
            int rel = endBeforeMarker - before.length();
            if (rel > 0 && rel <= delta.length()) {
                delta = delta.substring(0, rel);
            }
        }
        delta = delta.trim();
        return delta.isEmpty() ? "(no output)" : delta;
    }

    // ---------------------------------------------------------------- session build

    @Nullable
    private TerminalSession buildSession(Context context) {
        String nativeDir = context.getApplicationInfo().nativeLibraryDir;
        File proot = new File(nativeDir, "libproot.so");
        File rootfs = Installer.Companion.rootfsDir(context);
        ubuntu = proot.isFile() && new File(rootfs, "bin").isDirectory();

        if (ubuntu) {
            return buildUbuntuSession(context, proot, rootfs, nativeDir);
        }
        // Fallback: plain system shell so the agent still works without Ubuntu installed.
        List<String> args = new ArrayList<>();
        args.add("/system/bin/sh");
        List<String> env = new ArrayList<>();
        env.add("PATH=/system/bin:/system/xbin");
        env.add("HOME=" + context.getFilesDir().getAbsolutePath());
        env.add("TERM=xterm-256color");
        return new TerminalSession("/system/bin/sh", context.getFilesDir().getAbsolutePath(),
                args.toArray(new String[0]), env.toArray(new String[0]), null, this);
    }

    @Nullable
    private TerminalSession buildUbuntuSession(Context context, File proot, File rootfs, String nativeDir) {
        File home = Installer.Companion.homeDir(context);
        if (!home.exists()) home.mkdirs();

        List<String> args = new ArrayList<>();
        args.add(proot.getAbsolutePath());
        args.add("--kill-on-exit");
        args.add("-0");
        args.add("--link2symlink");
        args.add("-r");
        args.add(rootfs.getAbsolutePath());
        args.add("-b");
        args.add("/dev");
        args.add("-b");
        args.add("/proc");
        args.add("-b");
        args.add("/sys");
        args.add("-b");
        args.add(home.getAbsolutePath() + ":/root");
        File external = new File("/storage/emulated/0");
        if (external.isDirectory()) {
            args.add("-b");
            args.add(external.getAbsolutePath() + ":/sdcard");
            args.add("-b");
            args.add(external.getAbsolutePath() + ":" + external.getAbsolutePath());
        }
        args.add("-w");
        args.add("/root");

        boolean envUsable = new File(rootfs, "usr/bin/env").canExecute();
        if (envUsable) {
            args.add("/usr/bin/env");
            args.add("-i");
            args.add("HOME=/root");
            args.add("USER=root");
            args.add("LOGNAME=root");
            args.add("SHELL=/bin/bash");
            args.add("PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin");
            args.add("TERM=xterm-256color");
            args.add("COLORTERM=truecolor");
            args.add("LANG=C.UTF-8");
            args.add("/bin/bash");
            args.add("--login");
        } else {
            args.add("/bin/bash");
            args.add("--login");
        }

        List<String> env = new ArrayList<>();
        env.add("LD_LIBRARY_PATH=" + nativeDir);
        env.add("PROOT_TMP_DIR=" + context.getCacheDir().getAbsolutePath());
        env.add("PROOT_NO_SECCOMP=1");
        env.add("PROOT_LOADER=" + new File(nativeDir, "libproot-loader.so").getAbsolutePath());
        File loader32 = new File(nativeDir, "libproot-loader32.so");
        if (loader32.isFile()) {
            env.add("PROOT_LOADER_32=" + loader32.getAbsolutePath());
        }
        if (!envUsable) {
            env.add("HOME=/root");
            env.add("USER=root");
            env.add("LOGNAME=root");
            env.add("SHELL=/bin/bash");
            env.add("PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin");
            env.add("TERM=xterm-256color");
            env.add("LANG=C.UTF-8");
        }

        return new TerminalSession(proot.getAbsolutePath(), context.getFilesDir().getAbsolutePath(),
                args.toArray(new String[0]), env.toArray(new String[0]), null, this);
    }

    // ---------------------------------------------------------------- TerminalSessionClient

    @Override
    public void onTextChanged(TerminalSession changedSession) {
        // Headless: output is polled from the transcript buffer.
    }

    @Override
    public void onTitleChanged(TerminalSession changedSession) {
    }

    @Override
    public void onSessionFinished(TerminalSession finishedSession) {
        killed = true;
    }

    @Override
    public void onCopyTextToClipboard(TerminalSession terminalSession, String text) {
    }

    @Override
    public void onPasteTextFromClipboard(TerminalSession terminalSession) {
    }

    @Override
    public void onBell(TerminalSession session) {
    }

    @Override
    public void onColorsChanged(TerminalSession session) {
    }

    @Override
    public void onTerminalCursorStateChange(boolean state) {
    }

    @Override
    public Integer getTerminalCursorStyle() {
        return 0;
    }

    @Override
    public void logError(String tag, String message) {
    }

    @Override
    public void logWarn(String tag, String message) {
    }

    @Override
    public void logInfo(String tag, String message) {
    }

    @Override
    public void logDebug(String tag, String message) {
    }

    @Override
    public void logVerbose(String tag, String message) {
    }

    @Override
    public void logStackTraceWithMessage(String tag, String message, Exception e) {
    }

    @Override
    public void logStackTrace(String tag, Exception e) {
    }
}
