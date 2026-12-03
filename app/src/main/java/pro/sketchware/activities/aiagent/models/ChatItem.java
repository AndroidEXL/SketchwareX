package pro.sketchware.activities.aiagent.models;

import java.util.UUID;

/**
 * A single entry in an Ai Agent chat. Displayed in the chat {@link android.widget.ListView}:
 * <ul>
 *   <li>{@link #TYPE_USER} - a message sent by the user,</li>
 *   <li>{@link #TYPE_AI} - a plain text message produced by the model,</li>
 *   <li>{@link #TYPE_TERMINAL} - a terminal command; tapping it expands the command's
 *       output beneath it (tree node).</li>
 * </ul>
 */
public class ChatItem {

    public static final int TYPE_USER = 0;
    public static final int TYPE_AI = 1;
    public static final int TYPE_TERMINAL = 2;

    public int type;
    /** Text of user/AI messages. */
    public String text;
    /** For TYPE_AI: the raw model output the message came from (kept for API round-trips). */
    public String raw;
    /** For TYPE_TERMINAL: the command that was executed. */
    public String command;
    /** For TYPE_TERMINAL: captured command output, null while pending. */
    public String output;
    /** For TYPE_TERMINAL: process exit code, or -1 when unknown/killed. */
    public int exitCode = -1;
    /** For TYPE_TERMINAL: whether the tree node is expanded to show the output. */
    public transient boolean expanded;
    /** For TYPE_TERMINAL: whether the command is still running. */
    public transient boolean pending;

    public ChatItem() {
    }

    public static ChatItem user(String text) {
        ChatItem item = new ChatItem();
        item.type = TYPE_USER;
        item.text = text;
        return item;
    }

    public static ChatItem ai(String text, String raw) {
        ChatItem item = new ChatItem();
        item.type = TYPE_AI;
        item.text = text;
        item.raw = raw;
        return item;
    }

    public static ChatItem terminal(String command) {
        ChatItem item = new ChatItem();
        item.type = TYPE_TERMINAL;
        item.command = command;
        item.pending = true;
        return item;
    }
}
