package pro.sketchware.activities.aiagent;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Splits a model response into action blocks:
 * <pre>
 *   &lt;msg&gt;text for the user&lt;/msg&gt;
 *   &lt;term&gt;shell command&lt;/term&gt;
 *   &lt;edit path="relative/path"&gt;full file content&lt;/edit&gt;
 * </pre>
 * Text outside any block is treated as a plain message block.
 */
public final class BlockParser {

    public static final int TYPE_MSG = 0;
    public static final int TYPE_TERM = 1;
    public static final int TYPE_EDIT = 2;

    public static class Block {
        public final int type;
        public final String text;
        public final String path;

        Block(int type, String text, String path) {
            this.type = type;
            this.text = text;
            this.path = path;
        }
    }

    private static final Pattern BLOCK = Pattern.compile(
            "<(msg|term|edit)((?:\\s+path=(?:\"([^\"]*)\"|'([^']*)'))?)\\s*>(.*?)</\\1>",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);

    private BlockParser() {
    }

    public static List<Block> parse(String content) {
        List<Block> blocks = new ArrayList<>();
        if (content == null || content.trim().isEmpty()) return blocks;
        content = content.replace("```xml", "").replace("```", "");

        Matcher matcher = BLOCK.matcher(content);
        int last = 0;
        while (matcher.find()) {
            if (matcher.start() > last) {
                String outside = content.substring(last, matcher.start()).trim();
                if (!outside.isEmpty()) {
                    blocks.add(new Block(TYPE_MSG, outside, null));
                }
            }
            String tag = matcher.group(1).toLowerCase();
            String path = matcher.group(3) != null ? matcher.group(3)
                    : matcher.group(4) != null ? matcher.group(4) : null;
            String body = matcher.group(5) == null ? "" : matcher.group(5);
            switch (tag) {
                case "msg" -> blocks.add(new Block(TYPE_MSG,
                        unescapeXmlEntities(body.trim()), null));
                case "term" -> blocks.add(new Block(TYPE_TERM,
                        unescapeXmlEntities(body.trim()), null));
                case "edit" -> blocks.add(new Block(TYPE_EDIT, body, path));
            }
            last = matcher.end();
        }
        if (last < content.length()) {
            String outside = content.substring(last).trim();
            if (!outside.isEmpty()) {
                blocks.add(new Block(TYPE_MSG, outside, null));
            }
        }
        return blocks;
    }

    /** The chat format is XML-flavoured, so models often emit XML-escaped text
     * (shell "&&" becomes "&amp;&amp;"). Decode it for display/execution —
     * &amp; is replaced last so already-plain text stays untouched. */
    static String unescapeXmlEntities(String value) {
        if (value == null || !value.contains("&")) return value;
        return value
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&apos;", "'")
                .replace("&#39;", "'")
                .replace("&#34;", "\"")
                .replace("&amp;", "&");
    }
}
