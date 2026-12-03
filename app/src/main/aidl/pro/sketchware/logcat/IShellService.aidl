package pro.sketchware.logcat;

import android.os.ParcelFileDescriptor;

/**
 * Shell service bound through Shizuku. Runs inside the Shizuku server process
 * (uid 2000 "shell"), which is allowed to execute logcat and ps.
 * Transaction code 16777114 is reserved by the Shizuku server for destroy().
 */
interface IShellService {

    void destroy() = 16777114; // Destroy method defined by Shizuku server

    /**
     * Executes a command and returns a dup of its stdout file descriptor.
     * The caller reads from the returned descriptor; stderr is dropped.
     */
    ParcelFileDescriptor exec(in String[] cmd) = 1;
}
