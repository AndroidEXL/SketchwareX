package pro.sketchware.activities.logcat;

import android.os.ParcelFileDescriptor;
import android.os.RemoteException;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import pro.sketchware.logcat.IShellService;

/**
 * Shizuku user service implementation. Runs as the "shell" user inside the
 * Shizuku server process, so Runtime.exec succeeds for logcat/ps without root.
 * Kept alive by Shizuku for as long as LogCatService holds the binding.
 */
public class ShellService extends IShellService.Stub {

    private final List<Process> processes = new ArrayList<>();

    /** Constructor is required by Shizuku's user service loader. */
    public ShellService() {
    }

    @Override
    public ParcelFileDescriptor exec(String[] cmd) throws RemoteException {
        try {
            Process process = Runtime.getRuntime().exec(cmd);
            synchronized (processes) {
                processes.add(process);
            }
            // Process streams expose no FileDescriptor, so pump stdout into a
            // pipe and hand the reading end back to the caller.
            ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
            ParcelFileDescriptor readEnd = pipe[0];
            ParcelFileDescriptor writeEnd = pipe[1];
            Thread pump = new Thread(() -> {
                try (java.io.InputStream in = process.getInputStream();
                     ParcelFileDescriptor.AutoCloseOutputStream out =
                             new ParcelFileDescriptor.AutoCloseOutputStream(writeEnd)) {
                    byte[] buffer = new byte[8192];
                    int n;
                    while ((n = in.read(buffer)) != -1) {
                        out.write(buffer, 0, n);
                    }
                } catch (IOException ignored) {
                } finally {
                    process.destroy();
                }
            });
            pump.setDaemon(true);
            pump.start();
            return readEnd;
        } catch (IOException | IllegalArgumentException e) {
            throw new RemoteException(e.getMessage());
        }
    }

    @Override
    public void destroy() {
        synchronized (processes) {
            for (Process process : processes) {
                process.destroy();
            }
            processes.clear();
        }
        System.exit(0);
    }
}
