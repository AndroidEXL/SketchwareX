package pro.sketchware.activities.aiagent;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.EditText;
import android.widget.ListView;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.gson.JsonObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import mod.hey.studios.util.Helper;
import pro.sketchware.R;
import pro.sketchware.activities.aiagent.models.AiSettings;
import pro.sketchware.activities.aiagent.models.ChatItem;
import pro.sketchware.activities.aiagent.models.ChatSession;
import pro.sketchware.utility.FileUtil;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Ai Agent chat screen. The chat ListView mixes user messages, AI messages and
 * expandable terminal command nodes (tree). Run starts an agent loop that talks
 * to the configured API, executes terminal commands in the UbuntuTerminal session
 * and applies file edits to the project. Stop halts the bot and the terminal.
 */
public class AiAgentActivity extends BaseAppCompatActivity implements ChatHistoryBottomSheet.Listener {

    private static final int MAX_AGENT_STEPS = 12;
    private static final long COMMAND_TIMEOUT_MS = 90000;

    private AiChatStore store;
    private AiSettings settings;
    private final TerminalController terminal = new TerminalController();
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    private ChatSession chat;
    private ChatAdapter adapter;
    private final List<ChatItem> items = new ArrayList<>();

    private volatile boolean running;
    private volatile boolean stopRequested;
    /** Newest streamed partial text; the UI thread copies it into the live item. */
    private volatile String latestStreamText = "";
    private android.widget.ImageButton sendButton;
    /** The bubble currently being streamed live (removed once finalized). */
    private ChatItem liveItem;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        enableEdgeToEdgeNoContrast();
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_ai_agent);

        store = new AiChatStore(getIntent().getStringExtra("sc_id"));
        settings = store.loadSettings(this);
        chat = ChatSession.createNew(defaultChatName());

        ListView chatListView = findViewById(R.id.chatListView);
        adapter = new ChatAdapter(this, items);
        chatListView.setAdapter(adapter);

        MaterialToolbar toolbar = findViewById(R.id.topAppBar);
        toolbar.setTitle(chat.name);
        toolbar.setNavigationOnClickListener(Helper.getBackPressedClickListener(this));
        toolbar.inflateMenu(R.menu.menu_ai_agent);
        toolbar.setOnMenuItemClickListener(item -> {
            int id = item.getItemId();
            if (id == R.id.action_chat_history) {
                showHistory();
                return true;
            } else if (id == R.id.action_ai_settings) {
                launchSettings();
                return true;
            }
            return false;
        });

        sendButton = findViewById(R.id.sendButton);
        sendButton.setOnClickListener(v -> {
            if (running) {
                stopAgent();
            } else {
                sendUserMessage();
            }
        });
        updateEmptyState();
    }

    @Override
    public void onResume() {
        super.onResume();
        // Settings may have been edited in AiSettingsActivity since onCreate -
        // reload so the agent uses the endpoint/key the user just saved.
        settings = store.loadSettings(this);
    }

    private String defaultChatName() {
        return Helper.getResString(R.string.ai_agent_title) + " · " + Helper.getResString(R.string.ai_agent_new_chat);
    }

    //region User input

    private void sendUserMessage() {
        EditText input = findViewById(R.id.messageInput);
        String text = Helper.getText(input).trim();
        if (text.isEmpty()) return;

        items.add(ChatItem.user(text));
        chat.items = items;
        store.saveChat(chat);
        input.setText("");

        adapter.notifyDataSetChanged();
        updateEmptyState();
        if (!running) {
            startAgent();
        }
    }

    //endregion

    //region Agent loop

    private void startAgent() {
        if (running || items.isEmpty()) {
            if (items.isEmpty()) {
                SketchwareUtil.toastError(Helper.getResString(R.string.ai_agent_empty_title));
            }
            return;
        }
        // First user message names the chat so history entries are recognizable.
        if (chat.items.isEmpty()) {
            chat.name = firstLine(items.get(0).text, 40);
            ((MaterialToolbar) findViewById(R.id.topAppBar)).setTitle(chat.name);
        }

        running = true;
        stopRequested = false;
        updateSendButton();
        store.saveChat(chat);

        executor.execute(this::agentLoop);
    }

    private void agentLoop() {
        try {
            if (!terminal.ensureStarted(this)) {
                postError(Helper.getResString(R.string.ai_agent_terminal_unavailable));
                return;
            }

            for (int step = 0; step < MAX_AGENT_STEPS && !stopRequested; step++) {
                List<JsonObject> messages = buildApiMessages();

                // live bubble: grows as the model streams its reply
                ChatItem live = ChatItem.ai("", null);
                live.pending = true;
                liveItem = live;
                runOnUiSync(() -> {
                    items.add(live);
                    chat.items = items;
                });

                final long[] lastPaint = {0L};
                String content = AiApiClient.chatStream(settings, messages, partial -> {
                    if (stopRequested) {
                        // abort the stream: disconnects immediately, error is suppressed
                        throw new RuntimeException(new java.io.IOException("stopped"));
                    }
                    latestStreamText = partial;
                    // coalesce bursts: the UI thread paints the newest text at most
                    // ~8x/second; the item itself is only ever mutated on the UI
                    // thread so the ListView can never see an unnotified change
                    long now = android.os.SystemClock.elapsedRealtime();
                    if (now - lastPaint[0] < 125 && !stopRequested) {
                        return;
                    }
                    lastPaint[0] = now;
                    main.post(() -> {
                        live.text = latestStreamText;
                        adapter.notifyDataSetChanged();
                        updateEmptyState();
                    });
                });
                liveItem = null;
                runOnUiSync(() -> {
                    items.remove(live);
                    chat.items = items;
                });
                if (stopRequested) break;

                List<BlockParser.Block> blocks = BlockParser.parse(content);
                boolean executedCommand = false;

                for (BlockParser.Block block : blocks) {
                    if (stopRequested) break;
                    switch (block.type) {
                        case BlockParser.TYPE_MSG -> postAiMessage(block.text, content);
                        case BlockParser.TYPE_EDIT -> applyEdit(block);
                        case BlockParser.TYPE_TERM -> {
                            executedCommand = true;
                            runTerminalCommand(block.text);
                        }
                    }
                }

                if (!executedCommand) break; // the model is done acting
            }

            if (!stopRequested) {
                postInfo(Helper.getResString(R.string.ai_agent_done));
            }
        } catch (Exception e) {
            if (!stopRequested) {
                postError(Helper.getResString(R.string.ai_agent_api_failed, AiApiClient.describe(e)));
            }
        } finally {
            ChatItem leftover = liveItem;
            liveItem = null;
            if (leftover != null) {
                runOnUiSync(() -> {
                    items.remove(leftover);
                    chat.items = items;
                });
            }
            running = false;
            main.post(() -> {
                updateSendButton();
                adapter.notifyDataSetChanged();
                store.saveChat(chat);
                SketchwareUtil.toast(Helper.getResString(R.string.ai_agent_saved));
            });
        }
    }

    /** Runs a mutation of the adapter's data ON the UI thread and blocks the
     * calling (agent) thread until it has been applied, so a ListView layout
     * can never observe changed content without its notifyDataSetChanged. */
    private void runOnUiSync(Runnable mutation) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            mutation.run();
            adapter.notifyDataSetChanged();
            updateEmptyState();
            return;
        }
        CountDownLatch done = new CountDownLatch(1);
        main.post(() -> {
            try {
                mutation.run();
            } finally {
                done.countDown();
            }
        });
        try {
            done.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void runTerminalCommand(String command) {
        ChatItem item = ChatItem.terminal(command);
        runOnUiSync(() -> {
            items.add(item);
            chat.items = items;
        });

        TerminalController.Result result = terminal.runCommand(command, COMMAND_TIMEOUT_MS);

        runOnUiSync(() -> {
            item.pending = false;
            item.output = result.output;
            item.exitCode = result.exitCode;
        });
        postAdapterChanged();
        store.saveChat(chat);

        if (result.killed) {
            postInfo(Helper.getResString(R.string.ai_agent_stopped));
        }
    }

    private void applyEdit(BlockParser.Block block) {
        String root = editRoot();
        if (block.path == null || block.path.contains("..") || block.path.startsWith("/")) {
            postAiMessage(Helper.getResString(R.string.ai_agent_edit_invalid_path), null);
            return;
        }
        File destination = new File(root, block.path);
        try {
            File parent = destination.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            FileUtil.writeFile(destination.getAbsolutePath(), block.text);
            postAiMessage(Helper.getResString(R.string.ai_agent_edit_applied_fmt, block.path), null);
        } catch (Exception e) {
            postError(Helper.getResString(R.string.ai_agent_edit_applied_fmt, block.path) + " — " + e.getMessage());
        }
    }

    private String editRoot() {
        String base = FileUtil.getExternalStorageDir() + "/.sketchware/mysc/" + getIntent().getStringExtra("sc_id");
        return AiSettings.TARGET_GRADLE.equals(settings.editTarget) ? base + "/app" : base;
    }

    /** System prompt + full conversation, including terminal results, so the model "sees" the terminal. */
    private List<JsonObject> buildApiMessages() {
        List<JsonObject> messages = new ArrayList<>();
        String root = editRoot();
        boolean gradleTarget = AiSettings.TARGET_GRADLE.equals(settings.editTarget);
        String structure;
        if (gradleTarget) {
            structure = ""
                    + "GRADLE target structure (relative to " + root + "):\n"
                    + "- Standard Android project: app/src/main/java/**, app/src/main/res/layout/**, app/src/main/AndroidManifest.xml.\n"
                    + "- PAGES = existing activities. When the user asks to change/replace a screen or page, EDIT THE\n"
                    + "  EXISTING activity java/kotlin file and its layout xml IN PLACE. NEVER create a new Activity,\n"
                    + "  Fragment or layout file unless the user explicitly asks for a NEW page. NEVER add <activity>\n"
                    + "  entries to the manifest for a modified page.\n"
                    + "- Content must live inside the container the user names (e.g. inside the TabLayout/ViewPager\n"
                    + "  area), not as a separate screen.\n";
        } else {
            structure = ""
                    + "SKETCHWARE project structure (relative to " + root + "):\n"
                    + "- project               JSON array listing ALL pages. Each entry: {\"fileName\":\"main\",\"fileType\":0,...}\n"
                    + "                        (fileType: 0=activity, 1=customview, 2=drawer). javaName of a page = derived\n"
                    + "                        from fileName (main -> MainActivity.java, second -> SecondActivity.java, ...).\n"
                    + "- view/<fileName>.xml   The DESIGN of one page: JSON array of ViewBean objects (Gson, @Expose fields:\n"
                    + "                        id,type,index,parent,parentType,layout,text,...).\n"
                    + "- file/<javaName>       The LOGIC of one page: JSON object mapping each event key to an array of\n"
                    + "                        BlockBean ({id,type,typeName,opCode,spec,parameters,nextBlock,subStack1,subStack2,...}).\n"
                    + "- logic/<name>_moreBlock  MoreBlock definitions: JSON array of BlockBean.\n"
                    + "HARD RULES for design/logic work:\n"
                    + "1. To replace or modify the design of an EXISTING page: overwrite THAT page's existing file\n"
                    + "   view/<fileName>.xml with the full new JSON array. NEVER create a new page and NEVER add an\n"
                    + "   entry to \"project\" unless the user explicitly asks for a brand-new page.\n"
                    + "2. To change the logic of an existing page: overwrite THAT page's existing file/<javaName> with\n"
                    + "   the full updated JSON object. Never put the logic of page X into a new or different file.\n"
                    + "3. The ViewBean array is FLAT; the tree is rebuilt from \"parent\" (id of the parent view, or\n"
                    + "   \"root\" for top-level), \"parentType\" and \"index\" (0-based position among siblings). Children\n"
                    + "   of a container (TabLayout, ViewPager, LinearLayout, ...) MUST have parent=<that container's\n"
                    + "   id> so they render INSIDE it. Never flatten tab content at root level or into a new page.\n"
                    + "4. Keep every view the user did not ask to change: preserve their id/parent/index wiring. Only\n"
                    + "   replace what was requested.\n"
                    + "5. BEFORE editing any page file, run `cat` on it with <term> to learn its exact JSON shape, then\n"
                    + "   emit the FULL new file content in the same shape (valid JSON, same field names).\n";
        }
        String system = "You are Ai Agent embedded inside Sketchware Pro on Android. "
                + "You control a real terminal (Ubuntu bash via PRoot, running as root) and you can edit project files.\n"
                + "Reply ONLY with one or more of these blocks:\n"
                + "<msg>short message to the user</msg>\n"
                + "<term>one shell command</term>\n"
                + "<edit path=\"relative/path\">full new file content</edit>\n"
                + "Rules:\n"
                + "- Edit target: " + (gradleTarget ? "GRADLE" : "SKETCHWARE")
                + " project files. Relative paths resolve against: " + root + "\n"
                + "- The same path is available inside the terminal at /sdcard" + root.replace(FileUtil.getExternalStorageDir(), "") + "\n"
                + structure
                + "- After each <term> block you will receive the command output; use it before deciding the next step.\n"
                + "- Run commands non-interactively (yes |, flags like -y). Keep messages short. Reply in the user's language.\n"
                + "- When nothing needs to run anymore, reply with a single <msg> block summarizing what was done.";
        messages.add(AiApiClient.message("system", system));

        synchronized (items) {
            for (ChatItem item : items) {
                if (item.type == ChatItem.TYPE_USER) {
                    messages.add(AiApiClient.message("user", item.text));
                } else if (item.type == ChatItem.TYPE_AI) {
                    messages.add(AiApiClient.message("assistant", item.raw != null ? item.raw : item.text));
                } else {
                    messages.add(AiApiClient.message("assistant", "<term>" + item.command + "</term>"));
                    if (item.output != null) {
                        String output = item.output + (item.exitCode >= 0 ? "\n(exit " + item.exitCode + ")" : "");
                        messages.add(AiApiClient.message("user", "[Terminal output]\n" + output));
                    }
                }
            }
        }
        return messages;
    }

    private void stopAgent() {
        stopRequested = true;
        running = false;
        terminal.stop();
        SketchwareUtil.toast(Helper.getResString(R.string.ai_agent_stopped));
        updateSendButton();
    }

    //endregion

    //region History / settings

    private void showHistory() {
        ChatHistoryBottomSheet sheet = new ChatHistoryBottomSheet();
        sheet.init(store, this);
        sheet.show(getSupportFragmentManager(), "chatHistory");
    }

    private void launchSettings() {
        android.content.Intent intent = new android.content.Intent(this, AiSettingsActivity.class);
        intent.putExtra("sc_id", getIntent().getStringExtra("sc_id"));
        startActivity(intent);
    }

    @Override
    public void onChatSelected(ChatSession session) {
        chat = session;
        synchronized (items) {
            items.clear();
            items.addAll(session.items != null ? session.items : new ArrayList<>());
            chat.items = items;
        }
        ((MaterialToolbar) findViewById(R.id.topAppBar)).setTitle(chat.name);
        adapter.notifyDataSetChanged();
        updateEmptyState();
        settings = store.loadSettings(this);
    }

    @Override
    public void onNewChatRequested() {
        chat = ChatSession.createNew(defaultChatName());
        synchronized (items) {
            items.clear();
        }
        ((MaterialToolbar) findViewById(R.id.topAppBar)).setTitle(chat.name);
        adapter.notifyDataSetChanged();
        updateEmptyState();
    }

    @Override
    public void onChatDeleted(ChatSession session) {
        if (session.id.equals(chat.id)) {
            onNewChatRequested();
        }
    }

    //endregion

    //region UI helpers

    private void postAiMessage(String text, String raw) {
        runOnUiSync(() -> {
            items.add(ChatItem.ai(text, raw));
            chat.items = items;
        });
        postAdapterChanged();
    }

    private void postInfo(String text) {
        postAiMessage(text, null);
    }

    private void postError(String text) {
        postAiMessage("⚠️ " + text, null);
    }

    private void postAdapterChanged() {
        main.post(() -> {
            adapter.notifyDataSetChanged();
            updateEmptyState();
        });
    }

    private void updateEmptyState() {
        findViewById(R.id.noContentLayout).setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
    }

    /** The single input-bar icon flips between send (idle) and stop (agent running). */
    private void updateSendButton() {
        sendButton.setImageResource(running ? R.drawable.ic_mtrl_stop : R.drawable.ic_ai_send);
        sendButton.setContentDescription(getString(
                running ? R.string.ai_agent_stop : R.string.ai_agent_send));
        if (running) {
            sendButton.setColorFilter(ContextCompat.getColor(this,
                    android.R.color.holo_red_light));
        } else {
            sendButton.setColorFilter(null);
        }
    }

    private static String firstLine(String text, int max) {
        if (text == null) return "Chat";
        String line = text.split("\n", 2)[0].trim();
        return line.length() > max ? line.substring(0, max) + "…" : line;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        stopRequested = true;
        if (running) {
            terminal.stop();
        }
        executor.shutdownNow();
    }
}
