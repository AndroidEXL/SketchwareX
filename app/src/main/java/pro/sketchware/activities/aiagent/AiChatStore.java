package pro.sketchware.activities.aiagent;

import android.content.Context;
import android.content.SharedPreferences;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.File;
import java.io.FilenameFilter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import pro.sketchware.activities.aiagent.models.AiSettings;
import pro.sketchware.activities.aiagent.models.ChatSession;
import pro.sketchware.utility.FileUtil;

/**
 * Persistence for the Ai Agent: connection settings live in SharedPreferences,
 * chat conversations live as one JSON file per chat under
 * <code>/sdcard/.sketchware/data/&lt;sc_id&gt;/ai_chats/</code>.
 */
public class AiChatStore {

    private static final String PREFS = "ai_agent_settings";
    private static final Gson gson = new GsonBuilder().disableHtmlEscaping().create();

    public final File chatsDir;

    public AiChatStore(String sc_id) {
        File dir = new File(FileUtil.getExternalStorageDir(),
                ".sketchware/data/" + sc_id + "/ai_chats");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        chatsDir = dir;
    }

    //region Settings

    public AiSettings loadSettings(Context context) {
        AiSettings settings = new AiSettings();
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        settings.endpoint = prefs.getString("endpoint", settings.endpoint);
        settings.apiKey = prefs.getString("apiKey", "");
        settings.model = prefs.getString("model", "");
        settings.editTarget = prefs.getString("editTarget", AiSettings.TARGET_SKETCHWARE);
        return settings;
    }

    public void saveSettings(Context context, AiSettings settings) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("endpoint", settings.endpoint)
                .putString("apiKey", settings.apiKey)
                .putString("model", settings.model)
                .putString("editTarget", settings.editTarget)
                .apply();
    }

    //endregion

    //region Chats

    public List<ChatSession> listChats() {
        List<ChatSession> chats = new ArrayList<>();
        File[] files = chatsDir.listFiles((FilenameFilter) (d, name) -> name.endsWith(".json"));
        if (files != null) {
            Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
            for (File file : files) {
                try {
                    chats.add(gson.fromJson(FileUtil.readFile(file.getAbsolutePath()), ChatSession.class));
                } catch (Exception ignored) {
                }
            }
        }
        return chats;
    }

    public ChatSession loadChat(String id) {
        File file = chatFile(id);
        if (!file.exists()) return null;
        try {
            return gson.fromJson(FileUtil.readFile(file.getAbsolutePath()), ChatSession.class);
        } catch (Exception e) {
            return null;
        }
    }

    public void saveChat(ChatSession session) {
        FileUtil.writeFile(chatFile(session.id).getAbsolutePath(), gson.toJson(session));
    }

    public void deleteChat(String id) {
        FileUtil.deleteFile(chatFile(id).getAbsolutePath());
    }

    public List<ChatSession> listChatsSorted() {
        List<ChatSession> chats = listChats();
        Collections.sort(chats, (a, b) -> Long.compare(b.createdAt, a.createdAt));
        return chats;
    }

    private File chatFile(String id) {
        return new File(chatsDir, id + ".json");
    }

    //endregion
}
