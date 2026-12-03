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


    /**
     * Streaming chat: requests the OpenAI-compatible endpoint with
     * {@code stream:true} and invokes {@code onDelta} with the accumulated
     * reply every time a chunk arrives, so the UI can show the reply LIVE.
     * Returns the full final content.
     * <p>
     * Endpoints that ignore the stream parameter simply answer with one JSON
     * object; that case is detected and parsed the same as {@link #chat}.
     */
    public static String chatStream(AiSettings settings, List<JsonObject> messages,
                                    java.util.function.Consumer<String> onDelta) throws IOException {
        JsonObject body = new JsonObject();
        if (settings.model != null && !settings.model.trim().isEmpty()) {
            body.addProperty("model", settings.model.trim());
        }
        JsonArray array = new JsonArray();
        for (JsonObject message : messages) {
            array.add(message);
        }
        body.add("messages", array);
        body.addProperty("stream", true);

        HttpURLConnection connection = (HttpURLConnection) new URL(settings.endpoint).openConnection();
        connection.setRequestMethod("POST");
        connection.setConnectTimeout(CONNECT_TIMEOUT);
        connection.setReadTimeout(READ_TIMEOUT);
        connection.setDoOutput(true);
        connection.setRequestProperty("Content-Type", "application/json");
        connection.setRequestProperty("Accept", "text/event-stream");
        if (settings.apiKey != null && !settings.apiKey.trim().isEmpty()) {
            connection.setRequestProperty("Authorization", "Bearer " + settings.apiKey.trim());
        }

        try (OutputStream os = connection.getOutputStream()) {
            os.write(gson.toJson(body).getBytes(StandardCharsets.UTF_8));
        }

        int status = connection.getResponseCode();
        if (status >= 400) {
            StringBuilder error = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    connection.getErrorStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    error.append(line).append('\n');
                }
            } finally {
                connection.disconnect();
            }
            throw new IOException("HTTP " + status + ": " + trim(error.toString()));
        }

        StringBuilder raw = new StringBuilder();
        StringBuilder content = new StringBuilder();
        boolean streamed = false;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                connection.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                raw.append(line).append('\n');
                if (!line.startsWith("data:")) {
                    continue;
                }
                String data = line.substring(5).trim();
                if ("[DONE]".equals(data)) {
                    break;
                }
                try {
                    JsonObject chunk = JsonParser.parseString(data).getAsJsonObject();
                    if (chunk.has("error") && chunk.get("error").isJsonObject()) {
                        throw new IOException(trim(chunk.get("error").getAsJsonObject().toString()));
                    }
                    if (!chunk.has("choices") || !chunk.get("choices").isJsonArray()
                            || chunk.getAsJsonArray("choices").size() == 0) {
                        continue;
                    }
                    JsonObject choice = chunk.getAsJsonArray("choices").get(0).getAsJsonObject();
                    if (!choice.has("delta") || !choice.getAsJsonObject("delta").has("content")) {
                        continue;
                    }
                    String piece = choice.getAsJsonObject("delta").get("content").getAsString();
                    content.append(piece);
                    streamed = true;
                    if (onDelta != null) {
                        onDelta.accept(content.toString());
                    }
                } catch (com.google.gson.JsonParseException ignored) {
                    // partial/keep-alive line - skip
                }
            }
        } finally {
            connection.disconnect();
        }

        if (streamed) {
            return content.toString();
        }
        // endpoint did not stream: fall back to a normal completion parse
        String response = raw.toString();
        JsonObject root = JsonParser.parseString(response).getAsJsonObject();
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
        throw new IOException("Unexpected response: " + trim(response));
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
