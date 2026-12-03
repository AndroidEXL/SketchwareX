package pro.sketchware.activities.aiagent.models;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** One saved chat conversation with its own messages ("each chat has its own data"). */
public class ChatSession {
    public String id;
    public String name;
    public long createdAt;
    public List<ChatItem> items = new ArrayList<>();

    public ChatSession() {
    }

    public static ChatSession createNew(String name) {
        ChatSession session = new ChatSession();
        session.id = UUID.randomUUID().toString();
        session.name = name;
        session.createdAt = System.currentTimeMillis();
        return session;
    }

    public String meta() {
        return items.size() + (items.size() == 1 ? " message" : " messages");
    }
}
