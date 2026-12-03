package pro.sketchware.activities.aiagent;

import android.app.Dialog;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import pro.sketchware.R;
import pro.sketchware.activities.aiagent.models.ChatSession;
import pro.sketchware.databinding.BottomSheetChatHistoryBinding;
import pro.sketchware.databinding.ItemAiHistoryBinding;

/**
 * Bottom sheet listing the saved chats; each chat keeps its own messages.
 * Tap loads it, long-press deletes it.
 */
public class ChatHistoryBottomSheet extends BottomSheetDialogFragment {

    private BottomSheetChatHistoryBinding binding;
    private AiChatStore store;
    private Listener listener;
    private final SimpleDateFormat dateFormat =
            new SimpleDateFormat("MMM d, HH:mm", Locale.getDefault());

    public interface Listener {
        void onChatSelected(ChatSession session);

        void onNewChatRequested();

        void onChatDeleted(ChatSession session);
    }

    public void init(AiChatStore store, Listener listener) {
        this.store = store;
        this.listener = listener;
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        binding = BottomSheetChatHistoryBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        Dialog dialog = super.onCreateDialog(savedInstanceState);
        if (dialog instanceof BottomSheetDialog) {
            ((BottomSheetDialog) dialog).getBehavior().setPeekHeight(-1);
        }
        return dialog;
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        binding.btnNewChat.setOnClickListener(v -> {
            dismiss();
            if (listener != null) listener.onNewChatRequested();
        });
        refresh();
    }

    public void refresh() {
        if (store == null) return;
        List<ChatSession> chats = store.listChatsSorted();
        binding.tvEmptyHistory.setVisibility(chats.isEmpty() ? View.VISIBLE : View.GONE);
        binding.historyListView.setAdapter(new HistoryAdapter(chats));
    }

    private class HistoryAdapter extends BaseAdapter {
        private final List<ChatSession> chats;

        HistoryAdapter(List<ChatSession> chats) {
            this.chats = chats;
        }

        @Override
        public int getCount() {
            return chats.size();
        }

        @Override
        public ChatSession getItem(int position) {
            return chats.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            ItemAiHistoryBinding binding = convertView != null && convertView.getTag() instanceof ItemAiHistoryBinding
                    ? (ItemAiHistoryBinding) convertView.getTag()
                    : ItemAiHistoryBinding.inflate(getLayoutInflater(), parent, false);
            binding.getRoot().setTag(binding);

            ChatSession chat = getItem(position);
            binding.tvChatName.setText(chat.name);
            binding.tvChatMeta.setText(chat.meta() + " · " + dateFormat.format(new Date(chat.createdAt)));

            binding.getRoot().setOnClickListener(v -> {
                dismiss();
                if (listener != null) listener.onChatSelected(chat);
            });
            binding.getRoot().setOnLongClickListener(v -> {
                confirmDelete(chat);
                return true;
            });
            return binding.getRoot();
        }
    }

    private void confirmDelete(ChatSession chat) {
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.ai_agent_delete_chat_title)
                .setMessage(R.string.ai_agent_delete_chat_msg)
                .setPositiveButton(R.string.common_word_delete, (d, w) -> {
                    store.deleteChat(chat.id);
                    refresh();
                    if (listener != null) listener.onChatDeleted(chat);
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }
}
