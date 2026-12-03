package pro.sketchware.activities.logcat;

/** One parsed logcat line, enriched with the owning package's name. */
public class LogEntry {

    public static final char LEVEL_VERBOSE = 'V';
    public static final char LEVEL_DEBUG = 'D';
    public static final char LEVEL_INFO = 'I';
    public static final char LEVEL_WARN = 'W';
    public static final char LEVEL_ERROR = 'E';
    public static final char LEVEL_FATAL = 'F';

    public long timestamp;
    public char level;
    public String tag;
    public int pid;
    /** Resolved package / process name; "unknown" until a ps snapshot maps the pid. */
    public String packageName = "unknown";
    /** Raw logcat line, shown in the detail sheet. */
    public String full;
    /** Message part of the line. */
    public String message;
}
