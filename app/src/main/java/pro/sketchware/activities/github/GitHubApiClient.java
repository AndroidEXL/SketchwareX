package pro.sketchware.activities.github;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Minimal synchronous GitHub REST client (v3) + OAuth Device Flow, built on
 * HttpURLConnection. All methods are blocking - call from background threads.
 *
 * Login uses the Device Flow (https://github.com/login/device), which only
 * needs the client id of the GitHub App/OAuth App, so no redirect endpoint
 * and no client secret are required on a phone.
 */
public final class GitHubApiClient {

    public static final String CLIENT_ID = "Ov23lidRRosu70RaZoHN";
    /** Full repository access incl. creating/deleting repos and contents. */
    public static final String SCOPE = "repo delete_repo workflow";

    private static final String API = "https://api.github.com";
    private static final Gson gson = new Gson();
    private static final int TIMEOUT = 30000;

    private GitHubApiClient() {
    }

    // ---------------------------------------------------------------- device flow

    public static class DeviceCodeResponse {
        public String deviceCode;
        public String userCode;
        public String verificationUri;
        public int interval = 5;
        public int expiresIn = 900;
    }

    public static DeviceCodeResponse startDeviceFlow() throws IOException {
        JsonObject body = new JsonObject();
        body.addProperty("client_id", CLIENT_ID);
        body.addProperty("scope", SCOPE);
        JsonObject root = postForm("https://github.com/login/device/code",
                "client_id=" + CLIENT_ID + "&scope=" + urlEncode(SCOPE));
        if (root.has("error")) {
            throw new IOException(root.get("error").getAsString());
        }
        DeviceCodeResponse response = new DeviceCodeResponse();
        response.deviceCode = root.get("device_code").getAsString();
        response.userCode = root.get("user_code").getAsString();
        response.verificationUri = root.get("verification_uri").getAsString();
        response.interval = root.has("interval") ? root.get("interval").getAsInt() : 5;
        response.expiresIn = root.has("expires_in") ? root.get("expires_in").getAsInt() : 900;
        return response;
    }

    /** Returns the access token, or null while authorization is still pending. */
    public static String pollDeviceToken(DeviceCodeResponse flow) throws IOException, PendingException, SlowDownException, ExpiredException {
        JsonObject root = postForm("https://github.com/login/oauth/access_token",
                "client_id=" + CLIENT_ID
                        + "&device_code=" + urlEncode(flow.deviceCode)
                        + "&grant_type=" + urlEncode("urn:ietf:params:oauth:grant-type:device_code"));
        if (root.has("access_token")) {
            return root.get("access_token").getAsString();
        }
        String error = root.has("error") ? root.get("error").getAsString() : "unknown";
        switch (error) {
            case "authorization_pending" -> throw new PendingException();
            case "slow_down" -> throw new SlowDownException();
            case "expired_token" -> throw new ExpiredException();
            default -> throw new IOException(error + (root.has("error_description")
                    ? ": " + root.get("error_description").getAsString() : ""));
        }
    }

    public static class PendingException extends Exception {
    }

    public static class SlowDownException extends Exception {
    }

    public static class ExpiredException extends Exception {
    }

    // ---------------------------------------------------------------- user / repos

    public static JsonObject getUser(String token) throws IOException {
        return get(token, "/user");
    }

    public static List<JsonObject> listRepos(String token) throws IOException {
        List<JsonObject> repos = new ArrayList<>();
        int page = 1;
        while (page <= 3) { // up to 300 repos
            JsonArray array = getArray(token,
                    "/user/repos?per_page=100&sort=updated&type=all&page=" + page);
            for (JsonElement element : array) {
                repos.add(element.getAsJsonObject());
            }
            if (array.size() < 100) break;
            page++;
        }
        return repos;
    }

    public static JsonObject createRepo(String token, String name, String description,
                                        boolean isPrivate, boolean autoInit) throws IOException {
        JsonObject body = new JsonObject();
        body.addProperty("name", name);
        if (description != null && !description.isEmpty()) {
            body.addProperty("description", description);
        }
        body.addProperty("private", isPrivate);
        body.addProperty("auto_init", autoInit);
        return request(token, "POST", "/user/repos", gson.toJson(body), 201);
    }

    public static JsonObject renameRepo(String token, String fullName, String newName) throws IOException {
        JsonObject body = new JsonObject();
        body.addProperty("name", newName);
        return request(token, "PATCH", "/repos/" + fullName, gson.toJson(body), 200);
    }

    public static void deleteRepo(String token, String fullName) throws IOException {
        request(token, "DELETE", "/repos/" + fullName, null, 204);
    }

    public static JsonObject getRepo(String token, String fullName) throws IOException {
        return get(token, "/repos/" + fullName);
    }

    // ---------------------------------------------------------------- contents

    /** Lists a directory. Returns entries with name/path/type(file|dir)/sha/download_url. */
    public static List<JsonObject> listContents(String token, String fullName,
                                                String path, String branch) throws IOException {
        String encoded = path == null || path.isEmpty() ? "" : "/" + encodePath(path);
        JsonArray array = getArray(token,
                "/repos/" + fullName + "/contents" + encoded + "?ref=" + urlEncode(branch));
        List<JsonObject> entries = new ArrayList<>();
        for (JsonElement element : array) {
            entries.add(element.getAsJsonObject());
        }
        return entries;
    }

    /** Returns [content, sha] of a text file. */
    public static String[] getFileContent(String token, String fullName,
                                          String path, String branch) throws IOException {
        String encoded = "/" + encodePath(path);
        JsonObject root = get(token,
                "/repos/" + fullName + "/contents" + encoded + "?ref=" + urlEncode(branch));
        String sha = root.has("sha") ? root.get("sha").getAsString() : null;
        String content = "";
        if (root.has("content") && !root.get("content").isJsonNull()) {
            String b64 = root.get("content").getAsString().replace("\n", "");
            content = new String(Base64.getDecoder().decode(b64), StandardCharsets.UTF_8);
        }
        return new String[]{content, sha};
    }

    /** Creates or updates a text file. Pass existingSha for updates. */
    public static void putFileContent(String token, String fullName, String path,
                                      String content, String message, String branch,
                                      String existingSha) throws IOException {
        JsonObject body = new JsonObject();
        body.addProperty("message", message);
        body.addProperty("content",
                android.util.Base64.encodeToString(content.getBytes(StandardCharsets.UTF_8),
                        android.util.Base64.NO_WRAP));
        body.addProperty("branch", branch);
        if (existingSha != null) {
            body.addProperty("sha", existingSha);
        }
        request(token, "PUT", "/repos/" + fullName + "/contents/" + encodePath(path),
                gson.toJson(body), 200);
    }

    public static void deleteFile(String token, String fullName, String path,
                                  String sha, String message, String branch) throws IOException {
        JsonObject body = new JsonObject();
        body.addProperty("message", message);
        body.addProperty("sha", sha);
        body.addProperty("branch", branch);
        request(token, "DELETE", "/repos/" + fullName + "/contents/" + encodePath(path),
                gson.toJson(body), 200);
    }

    // ---------------------------------------------------------------- git tree commits (folders)

    /** Tree entry: content != null => upsert; content == null && delete => remove path. */
    public static class TreeEntry {
        public String path;
        public String content; // null + delete=true removes the file
        public String blobSha; // when set, references an uploaded blob (binary-safe)
        public boolean delete;
    }

    /** Uploads raw bytes as a git blob (base64) and returns its sha. */
    public static String createBlob(String token, String fullName, byte[] data) throws IOException {
        JsonObject body = new JsonObject();
        body.addProperty("content",
                android.util.Base64.encodeToString(data, android.util.Base64.NO_WRAP));
        body.addProperty("encoding", "base64");
        JsonObject response = request(token, "POST", "/repos/" + fullName + "/git/blobs",
                gson.toJson(body), 201);
        return response.get("sha").getAsString();
    }

    /**
     * Creates one commit adding/updating/removing many files at once.
     * Requires the repo to have at least one commit (auto_init).
     */
    public static void commitTreeChanges(String token, String fullName, String branch,
                                         List<TreeEntry> entries, String message) throws IOException {
        JsonObject ref = get(token, "/repos/" + fullName + "/git/ref/heads/" + urlEncode(branch));
        String latestSha = ref.getAsJsonObject("object").get("sha").getAsString();
        JsonObject commit = get(token, "/repos/" + fullName + "/git/commits/" + latestSha);
        String baseTree = commit.getAsJsonObject("tree").get("sha").getAsString();

        JsonArray tree = new JsonArray();
        for (TreeEntry entry : entries) {
            JsonObject node = new JsonObject();
            node.addProperty("path", entry.path);
            node.addProperty("mode", "100644");
            node.addProperty("type", "blob");
            if (entry.delete) {
                node.addProperty("sha", (String) null); // sha null on base_tree deletes the file
            } else if (entry.blobSha != null) {
                node.addProperty("sha", entry.blobSha);
            } else {
                node.addProperty("content", entry.content);
            }
            tree.add(node);
        }

        JsonObject treeBody = new JsonObject();
        treeBody.addProperty("base_tree", baseTree);
        treeBody.add("tree", tree);
        JsonObject newTree = request(token, "POST", "/repos/" + fullName + "/git/trees",
                gson.toJson(treeBody), 201);
        String treeSha = newTree.get("sha").getAsString();

        JsonObject commitBody = new JsonObject();
        commitBody.addProperty("message", message);
        commitBody.addProperty("tree", treeSha);
        JsonArray parents = new JsonArray();
        parents.add(latestSha);
        commitBody.add("parents", parents);
        JsonObject newCommit = request(token, "POST", "/repos/" + fullName + "/git/commits",
                gson.toJson(commitBody), 201);
        String commitSha = newCommit.get("sha").getAsString();

        JsonObject refBody = new JsonObject();
        refBody.addProperty("sha", commitSha);
        refBody.addProperty("force", false);
        request(token, "PATCH", "/repos/" + fullName + "/git/refs/heads/" + urlEncode(branch),
                gson.toJson(refBody), 200);
    }

    // ---------------------------------------------------------------- GitHub Actions

    /** Latest workflow runs, newest first. */
    public static JsonArray listWorkflowRuns(String token, String fullName) throws IOException {
        JsonObject response = get(token, "/repos/" + fullName + "/actions/runs?per_page=5");
        return response.getAsJsonArray("workflow_runs");
    }

    /** Jobs of a workflow run. */
    public static JsonArray getWorkflowJobs(String token, String fullName, long runId) throws IOException {
        JsonObject response = get(token, "/repos/" + fullName + "/actions/runs/"
                + runId + "/jobs");
        return response.getAsJsonArray("jobs");
    }

    /** Artifacts of a workflow run. */
    public static JsonArray listRunArtifacts(String token, String fullName, long runId) throws IOException {
        JsonObject response = get(token, "/repos/" + fullName + "/actions/runs/"
                + runId + "/artifacts?per_page=50");
        return response.getAsJsonArray("artifacts");
    }

    /** Follows up to five 3xx hops; signed targets need the fresh unauthenticated
     * connection the loop builds. GitHub's log/artifact endpoints answer 303. */
    private static HttpURLConnection followRedirects(String token, String url) throws IOException {
        HttpURLConnection connection = open(token, url, "GET");
        for (int hop = 0; hop < 5; hop++) {
            int status = connection.getResponseCode();
            if (status != 301 && status != 302 && status != 303
                    && status != 307 && status != 308) {
                return connection;
            }
            String location = connection.getHeaderField("Location");
            connection.disconnect();
            if (location == null || location.isEmpty()) {
                throw new IOException("Redirect without Location (HTTP " + status + ")");
            }
            connection = (HttpURLConnection) new URL(location).openConnection();
        }
        throw new IOException("Too many redirects");
    }

    /** Downloads any URL as text, following unsigned redirects (used for job logs). */
    public static String downloadText(String token, String url) throws IOException {
        HttpURLConnection connection = followRedirects(token, url);
        int status = connection.getResponseCode();
        if (status >= 300) {
            throw new IOException("HTTP " + status);
        }
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8))) {
            StringBuilder builder = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                builder.append(line).append('\n');
            }
            return builder.toString();
        } finally {
            connection.disconnect();
        }
    }

    // ---------------------------------------------------------------- downloads

    /** Streams the repo zipball into destinationFile, following redirects. */
    public static void downloadRepoZip(String token, String fullName, String branch,
                                       File destinationFile) throws IOException {
        String url = API + "/repos/" + fullName + "/zipball/" + urlEncode(branch);
        downloadToFile(token, url, destinationFile);
    }

    /** Downloads a single file via its browser download_url. */
    public static void downloadRawFile(String token, String downloadUrl,
                                       File destinationFile) throws IOException {
        downloadToFile(token, downloadUrl, destinationFile);
    }

    private static void downloadToFile(String token, String url, File destination) throws IOException {
        HttpURLConnection connection = followRedirects(token, url);
        int status = connection.getResponseCode();
        if (status >= 300) {
            throw new IOException("HTTP " + status);
        }
        File parent = destination.getParentFile();
        if (parent != null) parent.mkdirs();
        try (InputStream in = connection.getInputStream();
             OutputStream out = new FileOutputStream(destination)) {
            byte[] buffer = new byte[16384];
            int n;
            while ((n = in.read(buffer)) != -1) {
                out.write(buffer, 0, n);
            }
        } finally {
            connection.disconnect();
        }
    }

    // ---------------------------------------------------------------- plumbing

    private static HttpURLConnection open(String token, String url, String method) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(TIMEOUT);
        connection.setReadTimeout(TIMEOUT);
        connection.setRequestMethod(method);
        connection.setRequestProperty("Accept", "application/vnd.github+json");
        connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
        connection.setRequestProperty("User-Agent", "SketchwarePro-GitHubMobile");
        if (token != null && !token.isEmpty()) {
            connection.setRequestProperty("Authorization", "Bearer " + token);
        }
        return connection;
    }

    private static JsonObject get(String token, String path) throws IOException {
        return request(token, "GET", path, null, 200);
    }

    private static JsonArray getArray(String token, String path) throws IOException {
        HttpURLConnection connection = open(token, API + path, "GET");
        String body = readBody(connection, 200);
        return JsonParser.parseString(body).getAsJsonArray();
    }

    private static JsonObject request(String token, String method, String path,
                                      String jsonBody, int expectedStatus) throws IOException {
        HttpURLConnection connection = open(token, API + path, method);
        if (jsonBody != null) {
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json");
            try (OutputStream os = connection.getOutputStream()) {
                os.write(jsonBody.getBytes(StandardCharsets.UTF_8));
            }
        }
        String body = readBody(connection, expectedStatus);
        return body == null || body.isEmpty() ? new JsonObject()
                : JsonParser.parseString(body).getAsJsonObject();
    }

    private static String readBody(HttpURLConnection connection, int expectedStatus) throws IOException {
        int status = connection.getResponseCode();
        StringBuilder response = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                status >= 400 ? connection.getErrorStream() : connection.getInputStream(),
                StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                response.append(line);
            }
        } catch (IOException ignored) {
            // 204 responses have no body
        } finally {
            connection.disconnect();
        }
        String body = response.toString();
        if (status != expectedStatus) {
            String message = body;
            try {
                JsonObject root = JsonParser.parseString(body).getAsJsonObject();
                if (root.has("message")) {
                    message = root.get("message").getAsString();
                }
            } catch (Exception ignored) {
            }
            throw new IOException("HTTP " + status + ": " + (message.isEmpty() ? connection.getResponseMessage() : message));
        }
        return body;
    }

    private static JsonObject postForm(String url, String formBody) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(TIMEOUT);
        connection.setReadTimeout(TIMEOUT);
        connection.setRequestMethod("POST");
        connection.setDoOutput(true);
        connection.setRequestProperty("Accept", "application/json");
        connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        connection.setRequestProperty("User-Agent", "SketchwarePro-GitHubMobile");
        try (OutputStream os = connection.getOutputStream()) {
            os.write(formBody.getBytes(StandardCharsets.UTF_8));
        }
        String body = readBody(connection, 200);
        return JsonParser.parseString(body).getAsJsonObject();
    }

    private static String urlEncode(String value) {
        try {
            return java.net.URLEncoder.encode(value, StandardCharsets.UTF_8.name());
        } catch (Exception e) {
            return value;
        }
    }

    /** Percent-encodes every path segment (keeps slashes). */
    private static String encodePath(String path) {
        String[] segments = path.split("/");
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < segments.length; i++) {
            if (i > 0) out.append('/');
            out.append(urlEncode(segments[i]));
        }
        return out.toString();
    }

    /** Unused escape hatch kept for future binary uploads. */
    public static byte[] readAllBytes(InputStream stream) throws IOException {
        java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int n;
        while ((n = stream.read(chunk)) != -1) {
            buffer.write(chunk, 0, n);
        }
        return buffer.toByteArray();
    }
}
