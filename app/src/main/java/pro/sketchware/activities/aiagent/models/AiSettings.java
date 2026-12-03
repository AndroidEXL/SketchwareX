package pro.sketchware.activities.aiagent.models;

/**
 * AI Agent connection settings, edited from the AI settings screen (ListView).
 * The endpoint is an OpenAI-compatible chat URL such as https://api.test/v1/chat.
 */
public class AiSettings {

    public static final String TARGET_SKETCHWARE = "sketchware";
    public static final String TARGET_GRADLE = "gradle";

    public String endpoint = "https://api.test/v1/chat";
    public String apiKey = "";
    /** Optional; when empty the endpoint's default model is used. */
    public String model = "";
    /** Where <edit> blocks are applied: {@link #TARGET_SKETCHWARE} or {@link #TARGET_GRADLE}. */
    public String editTarget = TARGET_SKETCHWARE;
}
