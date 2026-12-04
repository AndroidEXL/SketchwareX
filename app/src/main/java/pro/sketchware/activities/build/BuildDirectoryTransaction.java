package pro.sketchware.activities.build;

import java.io.File;
import java.io.IOException;
import java.util.UUID;

/** Isolates a build attempt from the last generated project and its APK. */
public final class BuildDirectoryTransaction {
    private BuildDirectoryTransaction() { }

    public static File createAttempt(File current, String kind) throws IOException {
        File parent = current.getAbsoluteFile().getParentFile();
        if (parent == null || (!parent.isDirectory() && !parent.mkdirs())) {
            throw new IOException("Cannot create build parent directory: " + parent);
        }
        File attempt = new File(parent, current.getName() + "-" + kind + "-" + UUID.randomUUID());
        if (!attempt.mkdir()) throw new IOException("Cannot create build directory: " + attempt);
        return attempt;
    }

    /** Only promote a successful build. Keep the previous complete tree as a backup. */
    public static void publish(File attempt, File current) throws IOException {
        File backup = null;
        if (current.exists()) {
            backup = new File(current.getParentFile(), current.getName() + "-previous-" + UUID.randomUUID());
            if (!current.renameTo(backup)) {
                throw new IOException("Cannot preserve previous build: " + current);
            }
        }
        if (!attempt.renameTo(current)) {
            if (backup != null && !backup.renameTo(current)) {
                throw new IOException("Cannot publish build; previous build kept at " + backup);
            }
            throw new IOException("Cannot publish build; previous build restored: " + current);
        }
    }
}
