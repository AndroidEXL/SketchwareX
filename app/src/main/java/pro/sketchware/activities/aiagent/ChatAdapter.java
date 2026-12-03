package pro.sketchware.activities.aiagent;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.TextView;

import java.util.List;

import pro.sketchware.activities.aiagent.models.ChatItem;
import pro.sketchware.databinding.ItemAiMsgAiBinding;
import pro.sketchware.databinding.ItemAiMsgUserBinding;
import androidx.core.content.ContextCompat;

import pro.sketchware.databinding.ItemAiTerminalBinding;

/** Chat ListView adapter: user bubbles, AI bubbles and expandable terminal (tree) items. */
class ChatAdapter extends BaseAdapter {

    private static final int TYPE_COUNT = 3;

    private final Context context;
    private final List<ChatItem> items;
    private final LayoutInflater inflater;

    ChatAdapter(Context context, List<ChatItem> items) {
        this.context = context;
        this.items = items;
        this.inflater = LayoutInflater.from(context);
    }

    @Override
    public int getCount() {
        return items.size();
    }

    @Override
    public ChatItem getItem(int position) {
        return items.get(position);
    }

    @Override
    public long getItemId(int position) {
        return position;
    }

    @Override
    public int getViewTypeCount() {
        return TYPE_COUNT;
    }

    @Override
    public int getItemViewType(int position) {
        return items.get(position).type;
    }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        ChatItem item = getItem(position);
        switch (item.type) {
            case ChatItem.TYPE_USER:
                return bindUser(item, convertView, parent);
            case ChatItem.TYPE_AI:
                return bindAi(item, convertView, parent);
            default:
                return bindTerminal(item, convertView, parent);
        }
    }

    private View bindUser(ChatItem item, View convertView, ViewGroup parent) {
        ItemAiMsgUserBinding binding;
        if (convertView instanceof ViewGroup && convertView.getTag() instanceof ItemAiMsgUserBinding) {
            binding = (ItemAiMsgUserBinding) convertView.getTag();
        } else {
            binding = ItemAiMsgUserBinding.inflate(inflater, parent, false);
            binding.getRoot().setTag(binding);
        }
        binding.tvMessage.setText(item.text);
        return binding.getRoot();
    }

    private View bindAi(ChatItem item, View convertView, ViewGroup parent) {
        ItemAiMsgAiBinding binding;
        if (convertView instanceof ViewGroup && convertView.getTag() instanceof ItemAiMsgAiBinding) {
            binding = (ItemAiMsgAiBinding) convertView.getTag();
        } else {
            binding = ItemAiMsgAiBinding.inflate(inflater, parent, false);
            binding.getRoot().setTag(binding);
        }
        binding.tvMessage.setText(item.pending
                ? (item.text.isEmpty() ? "…" : item.text + " ▏") : item.text);
        return binding.getRoot();
    }

    private View bindTerminal(ChatItem item, View convertView, ViewGroup parent) {
        ItemAiTerminalBinding binding;
        if (convertView instanceof ViewGroup && convertView.getTag() instanceof ItemAiTerminalBinding) {
            binding = (ItemAiTerminalBinding) convertView.getTag();
        } else {
            binding = ItemAiTerminalBinding.inflate(inflater, parent, false);
            binding.getRoot().setTag(binding);
        }

        binding.tvCommand.setText(item.pending ? item.command + " ▏" : item.command);
        // collapsed: 2 lines + hint; expanded: full command AND full output
        binding.tvCommand.setMaxLines(item.expanded ? Integer.MAX_VALUE : 2);
        boolean hasOutput = item.output != null && !item.output.isEmpty();
        binding.tvOutput.setText(item.output);
        binding.tvOutput.setVisibility(item.expanded && hasOutput ? View.VISIBLE : View.GONE);
        binding.tvOutputHint.setVisibility(!item.expanded && hasOutput ? View.VISIBLE : View.GONE);
        binding.imgChevron.setRotation(item.expanded ? 90f : 0f);

        if (item.pending) {
            binding.imgStatus.setAlpha(1f);
            binding.imgStatus.setColorFilter(ContextCompat.getColor(context,
                    pro.sketchware.R.color.ubuntu_orange));
        } else if (item.exitCode == 0) {
            binding.imgStatus.setAlpha(1f);
            binding.imgStatus.setColorFilter(ContextCompat.getColor(context,
                    android.R.color.holo_green_light));
        } else {
            binding.imgStatus.setAlpha(1f);
            binding.imgStatus.setColorFilter(ContextCompat.getColor(context,
                    android.R.color.holo_red_light));
        }

        binding.commandHeader.setOnClickListener(v -> {
            item.expanded = !item.expanded;
            notifyDataSetChanged();
        });
        return binding.getRoot();
    }
}
