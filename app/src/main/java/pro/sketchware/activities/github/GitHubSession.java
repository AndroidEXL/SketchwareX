package pro.sketchware.activities.github;

import android.content.Context;
import android.content.SharedPreferences;

import com.google.gson.JsonObject;

/**
 * Stores the GitHub access token + basic user info in app-private preferences.
 * The token is obtained once through the device flow and reused silently.
 */
public final class GitHubSession {

    private static final String PREFS = "github_session";

    private GitHubSession() {
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static boolean hasToken(Context context) {
        return prefs(context).getString("token", null) != null;
    }

    public static String getToken(Context context) {
        return prefs(context).getString("token", null);
    }

    public static void saveToken(Context context, String token) {
        prefs(context).edit().putString("token", token).apply();
    }

    public static void saveUser(Context context, JsonObject user) {
        prefs(context).edit()
                .putString("user_login", user.has("login") ? user.get("login").getAsString() : "")
                .putString("user_name", user.has("name") && !user.get("name").isJsonNull()
                        ? user.get("name").getAsString() : "")
                .apply();
    }

    public static String getUserLogin(Context context) {
        return prefs(context).getString("user_login", "");
    }

    public static String getUserName(Context context) {
        return prefs(context).getString("user_name", "");
    }

    public static void signOut(Context context) {
        prefs(context).edit().clear().apply();
    }
}
