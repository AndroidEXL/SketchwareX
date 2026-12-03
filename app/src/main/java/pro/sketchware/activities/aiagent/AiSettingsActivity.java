package pro.sketchware.activities.aiagent;

import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.TextView;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import mod.hey.studios.util.Helper;
import pro.sketchware.R;
import pro.sketchware.activities.aiagent.models.AiSettings;
import pro.sketchware.databinding.ActivityAiSettingsBinding;
import pro.sketchware.databinding.DialogInputLayoutBinding;
import pro.sketchware.databinding.ItemAiSettingBinding;
import pro.sketchware.utility.SketchwareUtil;

/** AI settings screen: a ListView holding the endpoint URL, optional API key, optional model and the edit target. */
public class AiSettingsActivity extends BaseAppCompatActivity {

    private AiSettings settings;
    private AiChatStore store;
    private ActivityAiSettingsBinding binding;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        enableEdgeToEdgeNoContrast();
        super.onCreate(savedInstanceState);
        binding = ActivityAiSettingsBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        binding.topAppBar.setNavigationOnClickListener(Helper.getBackPressedClickListener(this));

        store = new AiChatStore(getIntent().getStringExtra("sc_id"));
        settings = store.loadSettings(this);

        binding.settingsListView.setAdapter(new SettingsAdapter());
    }

    private void save() {
        store.saveSettings(this, settings);
    }

    private void showInputRow(int titleRes, String value, boolean masked, ValueConsumer consumer) {
        DialogInputLayoutBinding dialogBinding = DialogInputLayoutBinding.inflate(getLayoutInflater());
        dialogBinding.inputText.setText(value);
        dialogBinding.inputText.setHint(getString(titleRes));

        new MaterialAlertDialogBuilder(this)
                .setTitle(titleRes)
                .setView(dialogBinding.getRoot())
                .setNegativeButton(R.string.common_word_cancel, null)
                .setPositiveButton(R.string.common_word_save, (d, w) -> {
                    consumer.accept(Helper.getText(dialogBinding.inputText).trim());
                    save();
                    ((SettingsAdapter) binding.settingsListView.getAdapter()).notifyDataSetChanged();
                    SketchwareUtil.toast(Helper.getResString(R.string.common_word_saved));
                })
                .show();
    }

    private void showEditTargetRow() {
        String[] options = new String[]{
                getString(R.string.ai_settings_target_sketchware),
                getString(R.string.ai_settings_target_gradle)
        };
        int checked = AiSettings.TARGET_GRADLE.equals(settings.editTarget) ? 1 : 0;

        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.ai_settings_edit_target)
                .setSingleChoiceItems(options, checked, (dialog, which) -> {
                    settings.editTarget = which == 1 ? AiSettings.TARGET_GRADLE : AiSettings.TARGET_SKETCHWARE;
                    save();
                    ((SettingsAdapter) binding.settingsListView.getAdapter()).notifyDataSetChanged();
                    dialog.dismiss();
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private interface ValueConsumer {
        void accept(String value);
    }

    private class SettingsAdapter extends BaseAdapter {

        @Override
        public int getCount() {
            return 4;
        }

        @Override
        public Object getItem(int position) {
            return position;
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        private void bindTitleAndValue(ViewHolder holder, int titleRes, String value) {
            holder.title.setText(titleRes);
            holder.value.setText(value.isEmpty() ? "—" : value);
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            ViewHolder holder;
            if (convertView != null && convertView.getTag() instanceof ViewHolder) {
                holder = (ViewHolder) convertView.getTag();
            } else {
                ItemAiSettingBinding binding = ItemAiSettingBinding.inflate(getLayoutInflater(), parent, false);
                holder = new ViewHolder(binding);
                convertView = binding.getRoot();
                convertView.setTag(holder);
            }

            switch (position) {
                case 0 -> bindTitleAndValue(holder, R.string.ai_settings_endpoint, settings.endpoint);
                case 1 -> bindTitleAndValue(holder, R.string.ai_settings_api_key,
                        settings.apiKey.isEmpty() ? "" : "••••••••");
                case 2 -> bindTitleAndValue(holder, R.string.ai_settings_model, settings.model);
                default -> bindTitleAndValue(holder, R.string.ai_settings_edit_target,
                        AiSettings.TARGET_GRADLE.equals(settings.editTarget)
                                ? getString(R.string.ai_settings_target_gradle)
                                : getString(R.string.ai_settings_target_sketchware));
            }

            convertView.setOnClickListener(v -> {
                switch (position) {
                    case 0 -> showInputRow(R.string.ai_settings_endpoint, settings.endpoint, false,
                            value -> {
                                if (!value.isEmpty()) settings.endpoint = value;
                            });
                    case 1 -> showInputRow(R.string.ai_settings_api_key, settings.apiKey, true,
                            value -> settings.apiKey = value);
                    case 2 -> showInputRow(R.string.ai_settings_model, settings.model, false,
                            value -> settings.model = value);
                    default -> showEditTargetRow();
                }
            });
            return convertView;
        }

        private class ViewHolder {
            final TextView title;
            final TextView value;

            ViewHolder(ItemAiSettingBinding binding) {
                title = binding.tvSettingTitle;
                value = binding.tvSettingValue;
            }
        }
    }
}
