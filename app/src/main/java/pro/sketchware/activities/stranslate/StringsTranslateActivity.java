package pro.sketchware.activities.stranslate;

import android.annotation.SuppressLint;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.ContextCompat;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.xml.parsers.DocumentBuilderFactory;

import a.a.a.wq;
import mod.hey.studios.util.Helper;
import pro.sketchware.R;
import pro.sketchware.databinding.DialogInputLayoutBinding;
import pro.sketchware.databinding.ItemStVarBinding;
import pro.sketchware.utility.XmlUtil;

/**
 * Strings Translate screen: pick a source ("From") strings.xml variant and a
 * target ("To") variant, see the string variables as a tree, tap to reveal the
 * old (source) value, long-press to edit / restore / delete the entry in the
 * target file. The FAB creates a new translation file (values-&lt;lang&gt;) or
 * switches to an existing one.
 */
public class StringsTranslateActivity extends BaseAppCompatActivity {

    private String sc_id;
    private String resourceRoot;

    /** Source values in display order (from the "From" file). */
    private final LinkedHashMap<String, String> sourceMap = new LinkedHashMap<>();
    /** Target values currently on disk (from the "To" file). */
    private final LinkedHashMap<String, String> targetMap = new LinkedHashMap<>();
    /** Display entries: union of source and target keys in a stable order. */
    private final List<String> displayKeys = new ArrayList<>();
    private final List<String> expandedKeys = new ArrayList<>();

    /** Variant list, e.g. "" for values, "-ar" for values-ar. */
    private final List<String> variants = new ArrayList<>();
    private String fromVariant = "";
    private String toVariant = null;
    private ArrayAdapter<String> fromAdapter;
    private ArrayAdapter<String> toAdapter;

    private VarAdapter adapter;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_strings_translate);

        sc_id = getIntent().getStringExtra("sc_id");
        resourceRoot = wq.b(sc_id) + "/files/resource/";

        MaterialToolbar toolbar = findViewById(R.id.topAppBar);
        toolbar.setNavigationOnClickListener(Helper.getBackPressedClickListener(this));

        Spinner fromSpinner = findViewById(R.id.fromSpinner);
        Spinner toSpinner = findViewById(R.id.toSpinner);
        fromAdapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item);
        toAdapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item);
        fromAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        toAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        fromSpinner.setAdapter(fromAdapter);
        toSpinner.setAdapter(toAdapter);

        fromSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (position >= 0 && position < variants.size()) {
                    fromVariant = variants.get(position);
                    reload();
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        toSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (position >= 0 && position < variants.size()) {
                    toVariant = variants.get(position);
                    reload();
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        ListView varListView = findViewById(R.id.varListView);
        adapter = new VarAdapter();
        varListView.setAdapter(adapter);
        varListView.setOnItemClickListener((parent, view, position, id) -> {
            String key = displayKeys.get(position);
            if (expandedKeys.contains(key)) {
                expandedKeys.remove(key);
            } else {
                expandedKeys.add(key);
            }
            adapter.notifyDataSetChanged();
        });
        varListView.setOnItemLongClickListener((parent, view, position, id) -> {
            showActionsSheet(displayKeys.get(position));
            return true;
        });

        findViewById(R.id.fab).setOnClickListener(v -> showFileSheet());

        scanVariants();
    }

    // ---------------------------------------------------------------- variants & loading

    /** Discovers the default values folder and every values-XX variant that contains strings.xml. */
    private void scanVariants() {
        variants.clear();
        File valuesDir = new File(resourceRoot, "values");
        if (new File(valuesDir, "strings.xml").exists()) {
            variants.add("");
        }
        File[] dirs = new File(resourceRoot).listFiles();
        if (dirs != null) {
            List<String> found = new ArrayList<>();
            for (File dir : dirs) {
                if (dir.isDirectory() && dir.getName().startsWith("values-")
                        && new File(dir, "strings.xml").exists()) {
                    found.add(dir.getName().substring("values-".length()));
                }
            }
            Collections.sort(found);
            variants.addAll(found);
        }
        if (!variants.contains(fromVariant)) {
            fromVariant = variants.isEmpty() ? "" : variants.get(0);
        }
        if (toVariant == null || !variants.contains(toVariant)) {
            // Prefer a non-default target when one exists
            toVariant = variants.size() > 1 ? variants.get(1) : fromVariant;
        }

        List<String> labels = new ArrayList<>();
        for (String variant : variants) {
            labels.add(variantLabel(variant));
        }
        fromAdapter.clear();
        fromAdapter.addAll(labels);
        fromAdapter.notifyDataSetChanged();
        toAdapter.clear();
        toAdapter.addAll(labels);
        toAdapter.notifyDataSetChanged();

        ((Spinner) findViewById(R.id.fromSpinner)).setSelection(variants.indexOf(fromVariant));
        ((Spinner) findViewById(R.id.toSpinner)).setSelection(variants.indexOf(toVariant));

        reload();
    }

    private String variantLabel(String variant) {
        return variant == null || variant.isEmpty()
                ? getString(R.string.st_variant_default)
                : "values-" + variant;
    }

    /** variants hold the bare code ("" for default, "ar" for values-ar). */
    private File variantFile(String variant) {
        String folder = variant == null || variant.isEmpty() ? "values" : "values-" + variant;
        return new File(resourceRoot, folder + "/strings.xml");
    }

    private void reload() {
        sourceMap.clear();
        parseStringsXml(variantFile(fromVariant), sourceMap);
        targetMap.clear();
        parseStringsXml(variantFile(toVariant), targetMap);

        displayKeys.clear();
        for (String key : sourceMap.keySet()) {
            displayKeys.add(key);
        }
        // Target-only entries (not in source) go last
        for (String key : targetMap.keySet()) {
            if (!displayKeys.contains(key)) {
                displayKeys.add(key);
            }
        }

        expandedKeys.retainAll(displayKeys);
        adapter.notifyDataSetChanged();
        findViewById(R.id.emptyLayout).setVisibility(
                displayKeys.isEmpty() ? View.VISIBLE : View.GONE);
    }

    /** Parses a strings.xml file into an ordered name → value map. */
    private void parseStringsXml(File file, LinkedHashMap<String, String> into) {
        if (!file.exists()) return;
        try {
            Document document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file);
            document.getDocumentElement().normalize();
            NodeList nodes = document.getDocumentElement().getChildNodes();
            for (int i = 0; i < nodes.getLength(); i++) {
                Node node = nodes.item(i);
                if (node.getNodeType() == Node.ELEMENT_NODE
                        && node.getNodeName().equals("string")) {
                    Element element = (Element) node;
                    String name = element.getAttribute("name");
                    if (name != null && !name.isEmpty()) {
                        into.put(name, element.getTextContent());
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    // ---------------------------------------------------------------- saving

    /** Writes the target map back as a valid strings.xml (target order first, then new source keys). */
    private void saveTarget() {
        List<String> order = new ArrayList<>();
        for (String key : targetMap.keySet()) {
            order.add(key);
        }
        for (String key : sourceMap.keySet()) {
            if (!order.contains(key)) {
                order.add(key);
            }
        }

        StringBuilder xml = new StringBuilder();
        xml.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<resources>\n");
        for (String key : order) {
            xml.append("    <string name=\"").append(escape(key)).append("\">")
                    .append(escape(targetMap.get(key) == null ? "" : targetMap.get(key)))
                    .append("</string>\n");
        }
        xml.append("</resources>\n");
        File target = variantFile(toVariant);
        new File(target.getParent()).mkdirs();
        XmlUtil.saveXml(target.getAbsolutePath(), xml.toString());
    }

    private String escape(String value) {
        return value.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "\\'");
    }

    // ---------------------------------------------------------------- long-press actions

    private void showActionsSheet(String key) {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        View view = getLayoutInflater().inflate(R.layout.bottom_sheet_st_actions, null, false);
        TextView title = view.findViewById(R.id.tvTitle);
        title.setText(key);

        view.findViewById(R.id.action_edit).setOnClickListener(v -> {
            dialog.dismiss();
            showEditDialog(key);
        });
        view.findViewById(R.id.action_restore).setOnClickListener(v -> {
            dialog.dismiss();
            String old = sourceMap.get(key);
            if (old == null) old = "";
            targetMap.put(key, old);
            saveTarget();
            adapter.notifyDataSetChanged();
            Toast.makeText(this, Helper.getResString(R.string.st_restored), Toast.LENGTH_SHORT).show();
        });
        view.findViewById(R.id.action_delete).setOnClickListener(v -> {
            dialog.dismiss();
            new MaterialAlertDialogBuilder(this)
                    .setTitle(Helper.getResString(R.string.st_delete_title, key))
                    .setMessage(Helper.getResString(R.string.st_delete_msg))
                    .setPositiveButton(R.string.common_word_delete, (d, w) -> {
                        targetMap.remove(key);
                        saveTarget();
                        reload();
                        Toast.makeText(this, Helper.getResString(R.string.common_word_deleted_successfully),
                                Toast.LENGTH_SHORT).show();
                    })
                    .setNegativeButton(R.string.common_word_cancel, null)
                    .show();
        });

        dialog.setContentView(view);
        dialog.show();
    }

    private void showEditDialog(String key) {
        DialogInputLayoutBinding dialogBinding = DialogInputLayoutBinding.inflate(getLayoutInflater());
        EditText input = dialogBinding.inputText;
        String current = targetMap.containsKey(key)
                ? targetMap.get(key)
                : sourceMap.get(key);
        input.setText(current == null ? "" : current);

        new MaterialAlertDialogBuilder(this)
                .setTitle(Helper.getResString(R.string.st_edit_title, key))
                .setView(dialogBinding.getRoot())
                .setNegativeButton(R.string.common_word_cancel, null)
                .setPositiveButton(R.string.common_word_save, (d, w) -> {
                    targetMap.put(key, Helper.getText(input));
                    saveTarget();
                    adapter.notifyDataSetChanged();
                    Toast.makeText(this, Helper.getResString(R.string.st_saved), Toast.LENGTH_SHORT).show();
                })
                .show();
    }

    // ---------------------------------------------------------------- FAB: file management

    private void showFileSheet() {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        View view = getLayoutInflater().inflate(R.layout.bottom_sheet_st_file, null, false);

        EditText langInput = view.findViewById(R.id.langCodeInput);
        view.findViewById(R.id.btnCreateFile).setOnClickListener(v -> {
            String code = Helper.getText(langInput).trim().toLowerCase().replace(" ", "");
            if (code.isEmpty()) {
                Toast.makeText(this, Helper.getResString(R.string.st_lang_required), Toast.LENGTH_SHORT).show();
                return;
            }
            if (!code.matches("[a-zA-Z]{2,8}(_r[A-Z]{2})?")) {
                Toast.makeText(this, Helper.getResString(R.string.st_lang_invalid), Toast.LENGTH_SHORT).show();
                return;
            }
            createTranslationFile(code);
            dialog.dismiss();
        });

        ListView filesList = view.findViewById(R.id.filesListView);
        List<String> existing = new ArrayList<>(variants);
        filesList.setAdapter(new BaseAdapter() {
            @Override
            public int getCount() {
                return existing.size();
            }

            @Override
            public String getItem(int position) {
                return existing.get(position);
            }

            @Override
            public long getItemId(int position) {
                return position;
            }

            @SuppressLint("SetTextI18n")
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                View row = convertView != null ? convertView
                        : getLayoutInflater().inflate(R.layout.item_st_file, parent, false);
                String variant = getItem(position);
                LinkedHashMap<String, String> count = new LinkedHashMap<>();
                parseStringsXml(variantFile(variant), count);
                ((TextView) row.findViewById(R.id.tvFileName)).setText(
                        "values" + (variant.isEmpty() ? "" : "-" + variant) + "/strings.xml");
                ((TextView) row.findViewById(R.id.tvFileCount)).setText(
                        count.size() + " strings");
                row.setOnClickListener(v2 -> {
                    dialog.dismiss();
                    toVariant = variant;
                    ((Spinner) findViewById(R.id.toSpinner)).setSelection(variants.indexOf(variant));
                    reload();
                });
                return row;
            }
        });

        dialog.setContentView(view);
        dialog.show();
    }

    /** Creates values-<code>/strings.xml pre-filled with every source entry (empty values). */
    private void createTranslationFile(String code) {
        File dir = new File(resourceRoot, "values-" + code);
        if (!dir.exists()) dir.mkdirs();
        File file = new File(dir, "strings.xml");
        if (!file.exists()) {
            StringBuilder xml = new StringBuilder();
            xml.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<resources>\n");
            for (String key : sourceMap.keySet()) {
                xml.append("    <string name=\"").append(escape(key)).append("\"></string>\n");
            }
            xml.append("</resources>\n");
            XmlUtil.saveXml(file.getAbsolutePath(), xml.toString());
        }
        Toast.makeText(this, Helper.getResString(R.string.st_file_created, "values-" + code),
                Toast.LENGTH_SHORT).show();
        toVariant = code;
        scanVariants();
        ((Spinner) findViewById(R.id.toSpinner)).setSelection(variants.indexOf(toVariant));
        reload();
    }

    // ---------------------------------------------------------------- tree adapter

    private int statusColor(String key) {
        if (!targetMap.containsKey(key) || targetMap.get(key) == null || targetMap.get(key).isEmpty()) {
            return ContextCompat.getColor(this, android.R.color.holo_red_light);      // untranslated
        }
        String source = sourceMap.get(key);
        if (source != null && source.equals(targetMap.get(key))) {
            return ContextCompat.getColor(this, android.R.color.holo_orange_light);   // same as source
        }
        return ContextCompat.getColor(this, android.R.color.holo_green_light);        // translated
    }

    private String statusText(String key) {
        if (!targetMap.containsKey(key) || targetMap.get(key) == null || targetMap.get(key).isEmpty()) {
            return getString(R.string.st_status_untranslated);
        }
        String source = sourceMap.get(key);
        if (source != null && source.equals(targetMap.get(key))) {
            return getString(R.string.st_status_same);
        }
        return getString(R.string.st_status_translated);
    }

    private class VarAdapter extends BaseAdapter {

        @Override
        public int getCount() {
            return displayKeys.size();
        }

        @Override
        public String getItem(int position) {
            return displayKeys.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @SuppressLint("SetTextI18n")
        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            ItemStVarBinding binding;
            if (convertView != null && convertView.getTag() instanceof ItemStVarBinding) {
                binding = (ItemStVarBinding) convertView.getTag();
            } else {
                binding = ItemStVarBinding.inflate(getLayoutInflater(), parent, false);
                binding.getRoot().setTag(binding);
            }

            String key = getItem(position);
            binding.tvName.setText(key);
            binding.tvStatus.setText(statusText(key));
            android.graphics.drawable.Drawable dotBg = binding.statusDot.getBackground();
            if (dotBg != null) {
                dotBg.mutate().setTint(statusColor(key));
            }

            boolean expanded = expandedKeys.contains(key);
            binding.valuesArea.setVisibility(expanded ? View.VISIBLE : View.GONE);
            if (expanded) {
                String old = sourceMap.get(key);
                binding.tvOldValue.setText(old == null ? getString(R.string.st_not_in_source) : old);
                String current = targetMap.get(key);
                binding.tvCurrentValue.setText(current == null || current.isEmpty()
                        ? getString(R.string.st_status_untranslated) : current);
            }
            return binding.getRoot();
        }
    }
}
