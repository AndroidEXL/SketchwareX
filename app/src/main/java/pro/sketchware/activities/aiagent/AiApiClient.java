package pro.sketchware.activities.aiagent;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;

import pro.sketchware.activities.aiagent.models.AiSettings;

/**
 * Minimal synchronous client for an OpenAI-compatible chat completions endpoint
 * (e.g. https://api.test/v1/chat). Must be called from a background thread.
 */
public final class AiApiClient {

    private static final Gson gson = new Gson();
    private static final int CONNECT_TIMEOUT = 15000;
    private static final int READ_TIMEOUT = 120000;

    private AiApiClient() {
    }

    /** Builds {"role": ..., "content": ...} JSON objects. */
    public static JsonObject message(String role, String content) {
        JsonObject message = new JsonObject();
        message.addProperty("role", role);
        message.addProperty("content", content);
        return message;
    }

    public static String chat(AiSettings settings, List<JsonObject> messages) throws IOException {
        JsonObject body = new JsonObject();
        if (settings.model != null && !settings.model.trim().isEmpty()) {
            body.addProperty("model", settings.model.trim());
        }
        JsonArray array = new JsonArray();
        for (JsonObject message : messages) {
            array.add(message);
        }
        body.add("messages", array);

        HttpURLConnection connection = (HttpURLConnection) new URL(settings.endpoint).openConnection();
        connection.setRequestMethod("POST");
        connection.setConnectTimeout(CONNECT_TIMEOUT);
        connection.setReadTimeout(READ_TIMEOUT);
        connection.setDoOutput(true);
        connection.setRequestProperty("Content-Type", "application/json");
        connection.setRequestProperty("Accept", "application/json");
        if (settings.apiKey != null && !settings.apiKey.trim().isEmpty()) {
            connection.setRequestProperty("Authorization", "Bearer " + settings.apiKey.trim());
        }

        try (OutputStream os = connection.getOutputStream()) {
            os.write(gson.toJson(body).getBytes(StandardCharsets.UTF_8));
        }

        int status = connection.getResponseCode();
        StringBuilder response = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                status >= 400 ? connection.getErrorStream() : connection.getInputStream(),
                StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                response.append(line).append('\n');
            }
        } finally {
            connection.disconnect();
        }

        if (status >= 400) {
            throw new IOException("HTTP " + status + ": " + trim(response.toString()));
        }

        JsonObject root = JsonParser.parseString(response.toString()).getAsJsonObject();
        if (root.has("error") && root.get("error").isJsonObject()) {
            throw new IOException(trim(root.get("error").getAsJsonObject().toString()));
        }
        if (root.has("choices") && root.get("choices").isJsonArray()
                && root.getAsJsonArray("choices").size() > 0) {
            JsonObject choice = root.getAsJsonArray("choices").get(0).getAsJsonObject();
            if (choice.has("message") && choice.getAsJsonObject("message").has("content")) {
                return choice.getAsJsonObject("message").get("content").getAsString();
            }
        }
        throw new IOException("Unexpected response: " + trim(response.toString()));
    }

    /** Convenience overload for error messages. */
    public static String describe(Throwable t) {
        String message = t.getMessage();
        return (message == null || message.isEmpty()) ? t.getClass().getSimpleName() : message;
    }

    private static String trim(String s) {
        s = s.replace('\n', ' ').trim();
        return s.length() > 300 ? s.substring(0, 300) + "…" : s;
    }
}
