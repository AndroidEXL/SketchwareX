package com.besome.sketch.design;

import android.annotation.SuppressLint;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.besome.sketch.beans.ImageBean;
import com.besome.sketch.beans.LayoutBean;
import com.besome.sketch.beans.TextBean;
import com.besome.sketch.beans.ViewBean;
import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.appbar.MaterialToolbar;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;

import a.a.a.jC;
import mod.hey.studios.util.Helper;
import pro.sketchware.R;
import pro.sketchware.databinding.ItemLayoutInspectorNodeBinding;
import pro.sketchware.utility.SketchwareUtil;
import pro.sketchware.utility.ThemeUtils;

/**
 * Dev Tools › Layout Inspector. Opens from the design drawer and shows the
 * view hierarchy of the currently open page as an expandable tree, built
 * straight from the project's ViewBeans - no build required.
 */
public class LayoutInspectorActivity extends BaseAppCompatActivity {

    private String scId;
    private String xmlName;
    private TreeAdapter adapter;
    private final List<TreeNode> allNodes = new ArrayList<>();

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_layout_inspector);

        scId = getIntent().getStringExtra("sc_id");
        xmlName = getIntent().getStringExtra("xml_name");
        if (scId == null || scId.isEmpty() || xmlName == null || xmlName.isEmpty()) {
            finish();
            return;
        }
        if (xmlName.endsWith(".xml")) {
            xmlName = xmlName.substring(0, xmlName.length() - 4);
        }

        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setTitle(R.string.li_title);
        toolbar.setSubtitle(xmlName + ".xml");
        toolbar.setNavigationOnClickListener(Helper.getBackPressedClickListener(this));

        RecyclerView recycler = findViewById(R.id.view_tree);
        recycler.setLayoutManager(new LinearLayoutManager(this));
        adapter = new TreeAdapter();
        recycler.setAdapter(adapter);

        new Thread(this::loadTree).start();
    }

    private void loadTree() {
        List<TreeNode> nodes = new ArrayList<>();
        try {
            var projectDataManager = jC.a(scId);
            ArrayList<ViewBean> beans = projectDataManager.d(xmlName);
            if (beans == null) beans = new ArrayList<>();

            HashMap<String, ArrayList<ViewBean>> childrenOf = new HashMap<>();
            for (ViewBean bean : beans) {
                String key = isRoot(bean) ? "" : bean.parent;
                if (key == null) key = "";
                ArrayList<ViewBean> children = childrenOf.get(key);
                if (children == null) {
                    children = new ArrayList<>();
                    childrenOf.put(key, children);
                }
                children.add(bean);
            }
            for (ArrayList<ViewBean> children : childrenOf.values()) {
                Collections.sort(children, (a, b) -> Integer.compare(a.index, b.index));
            }
            buildNodes(nodes, "", childrenOf, 0);

            /* The page's FloatingActionButton is not part of the root layout. */
            ViewBean fab = projectDataManager.h(xmlName);
            if (fab != null && fab.id != null) {
                nodes.add(new TreeNode(fab, 0, false));
            }
        } catch (Exception e) {
            // keep whatever was collected; the page shows an empty state otherwise
        }

        List<TreeNode> collected = nodes;
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            allNodes.clear();
            allNodes.addAll(collected);
            adapter.rebuild();
            findViewById(R.id.tv_no_views).setVisibility(
                    collected.isEmpty() ? View.VISIBLE : View.GONE);
        });
    }

    private static boolean isRoot(ViewBean bean) {
        return bean.parent == null || bean.parent.isEmpty() || bean.parent.equals("root");
    }

    private void buildNodes(List<TreeNode> out, String parentId,
                            HashMap<String, ArrayList<ViewBean>> childrenOf, int depth) {
        ArrayList<ViewBean> children = childrenOf.get(parentId);
        if (children == null) return;
        for (ViewBean child : children) {
            ArrayList<ViewBean> grandChildren = childrenOf.get(child.id);
            out.add(new TreeNode(child, depth, grandChildren != null && !grandChildren.isEmpty()));
            buildNodes(out, child.id, childrenOf, depth + 1);
        }
    }

    private static class TreeNode {
        final ViewBean bean;
        final int depth;
        final boolean hasChildren;
        boolean expanded;

        TreeNode(ViewBean bean, int depth, boolean hasChildren) {
            this.bean = bean;
            this.depth = depth;
            this.hasChildren = hasChildren;
        }
    }

    private static String viewTypeName(int type) {
        return switch (type) {
            case ViewBean.VIEW_TYPE_LAYOUT_LINEAR -> "LinearLayout";
            case ViewBean.VIEW_TYPE_LAYOUT_RELATIVE -> "RelativeLayout";
            case ViewBean.VIEW_TYPE_LAYOUT_HSCROLLVIEW -> "HorizontalScrollView";
            case ViewBean.VIEW_TYPE_WIDGET_BUTTON -> "Button";
            case ViewBean.VIEW_TYPE_WIDGET_TEXTVIEW -> "TextView";
            case ViewBean.VIEW_TYPE_WIDGET_EDITTEXT -> "EditText";
            case ViewBean.VIEW_TYPE_WIDGET_IMAGEVIEW -> "ImageView";
            case ViewBean.VIEW_TYPE_WIDGET_WEBVIEW -> "WebView";
            case ViewBean.VIEW_TYPE_WIDGET_PROGRESSBAR -> "ProgressBar";
            case ViewBean.VIEW_TYPE_WIDGET_LISTVIEW -> "ListView";
            case ViewBean.VIEW_TYPE_WIDGET_SPINNER -> "Spinner";
            case ViewBean.VIEW_TYPE_WIDGET_CHECKBOX -> "CheckBox";
            case ViewBean.VIEW_TYPE_LAYOUT_VSCROLLVIEW -> "ScrollView";
            case ViewBean.VIEW_TYPE_WIDGET_SWITCH -> "Switch";
            case ViewBean.VIEW_TYPE_WIDGET_SEEKBAR -> "SeekBar";
            case ViewBean.VIEW_TYPE_WIDGET_CALENDARVIEW -> "CalendarView";
            case ViewBean.VIEW_TYPE_WIDGET_FAB -> "FloatingActionButton";
            case ViewBean.VIEW_TYPE_WIDGET_ADVIEW -> "AdView";
            case ViewBean.VIEW_TYPE_WIDGET_MAPVIEW -> "MapView";
            case mod.agus.jcoderz.beans.ViewBeans.VIEW_TYPE_WIDGET_RADIOBUTTON -> "RadioButton";
            case mod.agus.jcoderz.beans.ViewBeans.VIEW_TYPE_WIDGET_RATINGBAR -> "RatingBar";
            case mod.agus.jcoderz.beans.ViewBeans.VIEW_TYPE_WIDGET_VIDEOVIEW -> "VideoView";
            case mod.agus.jcoderz.beans.ViewBeans.VIEW_TYPE_WIDGET_SEARCHVIEW -> "SearchView";
            case mod.agus.jcoderz.beans.ViewBeans.VIEW_TYPE_WIDGET_AUTOCOMPLETETEXTVIEW -> "AutoCompleteTextView";
            case mod.agus.jcoderz.beans.ViewBeans.VIEW_TYPE_WIDGET_MULTIAUTOCOMPLETETEXTVIEW -> "MultiAutoCompleteTextView";
            case mod.agus.jcoderz.beans.ViewBeans.VIEW_TYPE_WIDGET_GRIDVIEW -> "GridView";
            case mod.agus.jcoderz.beans.ViewBeans.VIEW_TYPE_WIDGET_ANALOGCLOCK -> "AnalogClock";
            case mod.agus.jcoderz.beans.ViewBeans.VIEW_TYPE_WIDGET_DATEPICKER -> "DatePicker";
            case mod.agus.jcoderz.beans.ViewBeans.VIEW_TYPE_WIDGET_TIMEPICKER -> "TimePicker";
            case mod.agus.jcoderz.beans.ViewBeans.VIEW_TYPE_WIDGET_DIGITALCLOCK -> "DigitalClock";
            case mod.agus.jcoderz.beans.ViewBeans.VIEW_TYPE_LAYOUT_TABLAYOUT -> "TabLayout";
            case mod.agus.jcoderz.beans.ViewBeans.VIEW_TYPE_LAYOUT_VIEWPAGER -> "ViewPager";
            case mod.agus.jcoderz.beans.ViewBeans.VIEW_TYPE_LAYOUT_BOTTOMNAVIGATIONVIEW -> "BottomNavigationView";
            case mod.agus.jcoderz.beans.ViewBeans.VIEW_TYPE_WIDGET_BADGEVIEW -> "BadgeView";
            case mod.agus.jcoderz.beans.ViewBeans.VIEW_TYPE_WIDGET_PATTERNLOCKVIEW -> "PatternLockView";
            case mod.agus.jcoderz.beans.ViewBeans.VIEW_TYPE_LAYOUT_CARDVIEW -> "CardView";
            case mod.agus.jcoderz.beans.ViewBeans.VIEW_TYPE_LAYOUT_COLLAPSINGTOOLBARLAYOUT -> "CollapsingToolbarLayout";
            case mod.agus.jcoderz.beans.ViewBeans.VIEW_TYPE_LAYOUT_TEXTINPUTLAYOUT -> "TextInputLayout";
            case mod.agus.jcoderz.beans.ViewBeans.VIEW_TYPE_LAYOUT_SWIPEREFRESHLAYOUT -> "SwipeRefreshLayout";
            case mod.agus.jcoderz.beans.ViewBeans.VIEW_TYPE_LAYOUT_RADIOGROUP -> "RadioGroup";
            case mod.agus.jcoderz.beans.ViewBeans.VIEW_TYPE_WIDGET_MATERIALBUTTON -> "MaterialButton";
            case mod.agus.jcoderz.beans.ViewBeans.VIEW_TYPE_WIDGET_SIGNINBUTTON -> "SignInButton";
            case mod.agus.jcoderz.beans.ViewBeans.VIEW_TYPE_WIDGET_CIRCLEIMAGEVIEW -> "CircleImageView";
            case mod.agus.jcoderz.beans.ViewBeans.VIEW_TYPE_WIDGET_LOTTIEANIMATIONVIEW -> "LottieAnimationView";
            case mod.agus.jcoderz.beans.ViewBeans.VIEW_TYPE_WIDGET_YOUTUBEPLAYERVIEW -> "YoutubePlayerView";
            case mod.agus.jcoderz.beans.ViewBeans.VIEW_TYPE_WIDGET_OTPVIEW -> "OTPView";
            case mod.agus.jcoderz.beans.ViewBeans.VIEW_TYPE_WIDGET_CODEVIEW -> "CodeView";
            case mod.agus.jcoderz.beans.ViewBeans.VIEW_TYPE_WIDGET_RECYCLERVIEW -> "RecyclerView";
            default -> "View(" + type + ")";
        };
    }

    private static String describeSize(int size) {
        if (size == LayoutBean.LAYOUT_MATCH_PARENT) return "match_parent";
        if (size == LayoutBean.LAYOUT_WRAP_CONTENT) return "wrap_content";
        if (size == LayoutBean.LAYOUT_NOTUSED) return null;
        return size + " dp";
    }

    private static String describeColor(int color) {
        if (color == 0) return null;
        return String.format("#%08X", color);
    }

    private static String describeGravity(int gravity) {
        if (gravity == 0) return null;
        if ((gravity & Gravity.CENTER) == Gravity.CENTER) return "center";
        List<String> parts = new ArrayList<>();
        if ((gravity & Gravity.CENTER_VERTICAL) != 0) parts.add("center_vertical");
        if ((gravity & Gravity.CENTER_HORIZONTAL) != 0) parts.add("center_horizontal");
        if ((gravity & Gravity.TOP) != 0) parts.add("top");
        if ((gravity & Gravity.BOTTOM) != 0) parts.add("bottom");
        if ((gravity & Gravity.START) != 0) parts.add("start");
        else if ((gravity & Gravity.LEFT) != 0) parts.add("left");
        if ((gravity & Gravity.END) != 0) parts.add("end");
        else if ((gravity & Gravity.RIGHT) != 0) parts.add("right");
        return String.join("|", parts);
    }

    /** Row of "label: value"; null/empty values are skipped entirely. */
    private static void addDetail(ViewGroup container, String label, String value) {
        if (value == null || value.isEmpty()) return;
        TextView line = new TextView(container.getContext());
        line.setText(label + ":  " + value);
        line.setTextSize(12.5f);
        line.setTextColor(ThemeUtils.getColor(container.getContext(),
                R.attr.colorOnSurfaceVariant));
        container.addView(line, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private static void addDetails(ViewGroup container, ViewBean bean) {
        LayoutBean layout = bean.layout;
        if (!TextUtils.isEmpty(bean.convert)) {
            addDetail(container, "class", bean.convert);
        }
        addDetail(container, "width", layout == null ? null : describeSize(layout.width));
        addDetail(container, "height", layout == null ? null : describeSize(layout.height));

        if (layout != null) {
            if (bean.type == ViewBean.VIEW_TYPE_LAYOUT_LINEAR
                    || bean.type == mod.agus.jcoderz.beans.ViewBeans.VIEW_TYPE_LAYOUT_RADIOGROUP) {
                addDetail(container, "orientation",
                        layout.orientation == 1 ? "vertical" : "horizontal");
            }
            addDetail(container, "padding", joinSizes(layout.paddingLeft, layout.paddingTop,
                    layout.paddingRight, layout.paddingBottom));
            addDetail(container, "margins", joinSizes(layout.marginLeft, layout.marginTop,
                    layout.marginRight, layout.marginBottom));
            addDetail(container, "layout_gravity", describeGravity(layout.layoutGravity));
            String background = describeColor(layout.backgroundColor);
            if (background == null && !TextUtils.isEmpty(layout.backgroundResource)) {
                background = "@drawable/" + layout.backgroundResource;
            }
            if (background == null && !TextUtils.isEmpty(layout.backgroundResColor)) {
                background = "@color/" + layout.backgroundResColor;
            }
            addDetail(container, "background", background);
            if (layout.weight > 0) addDetail(container, "weight", String.valueOf(layout.weight));
        }

        TextBean text = bean.text;
        if (text != null && (!TextUtils.isEmpty(text.text) || text.textSize > 0
                || !TextUtils.isEmpty(text.hint))) {
            if (!TextUtils.isEmpty(text.text)) addDetail(container, "text", "\"" + text.text + "\"");
            if (text.textSize > 0) addDetail(container, "textSize", text.textSize + " sp");
            addDetail(container, "textColor", describeColor(text.textColor));
            if (!TextUtils.isEmpty(text.hint)) addDetail(container, "hint", "\"" + text.hint + "\"");
        }

        ImageBean image = bean.image;
        if (image != null && !TextUtils.isEmpty(image.resName)) {
            addDetail(container, "image", "@drawable/" + image.resName);
            if (!TextUtils.isEmpty(image.scaleType)) {
                addDetail(container, "scaleType", image.scaleType);
            }
        }

        if (bean.enabled == 0) addDetail(container, "enabled", "false");
        if (bean.clickable == 0) addDetail(container, "clickable", "false");
        if (!TextUtils.isEmpty(bean.inject)) addDetail(container, "inject", bean.inject);
        addDetail(container, "parent", bean.parent);
    }

    /** "L · T · R · B" in dp, only when at least one side is non-zero. */
    private static String joinSizes(int left, int top, int right, int bottom) {
        if (left == 0 && top == 0 && right == 0 && bottom == 0) return null;
        return left + " · " + top + " · " + right + " · " + bottom + " dp";
    }

    private class TreeAdapter extends RecyclerView.Adapter<TreeViewHolder> {
        private final List<TreeNode> visible = new ArrayList<>();

        /** Recomputes the flat visible list from allNodes respecting expansions. */
        void rebuild() {
            visible.clear();
            appendExpanded(allNodes, visible);
            notifyDataSetChanged();
        }

        private void appendExpanded(List<TreeNode> all, List<TreeNode> out) {
            for (TreeNode node : all) {
                out.add(node);
                if (node.hasChildren && node.expanded) {
                    appendExpanded(childrenOf(all, node), out);
                }
            }
        }

        private List<TreeNode> childrenOf(List<TreeNode> all, TreeNode parent) {
            List<TreeNode> children = new ArrayList<>();
            boolean afterParent = false;
            for (TreeNode node : all) {
                if (afterParent && node.depth <= parent.depth) break;
                if (afterParent && node.depth == parent.depth + 1) children.add(node);
                if (!afterParent && node.bean == parent.bean) afterParent = true;
            }
            return children;
        }

        @NonNull
        @Override
        public TreeViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            ItemLayoutInspectorNodeBinding binding =
                    ItemLayoutInspectorNodeBinding.inflate(
                            LayoutInflater.from(parent.getContext()), parent, false);
            return new TreeViewHolder(binding);
        }

        @Override
        public void onBindViewHolder(@NonNull TreeViewHolder holder, int position) {
            holder.bind(visible.get(position));
        }

        @Override
        public int getItemCount() {
            return visible.size();
        }
    }

    private class TreeViewHolder extends RecyclerView.ViewHolder {
        private final ItemLayoutInspectorNodeBinding binding;

        TreeViewHolder(ItemLayoutInspectorNodeBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }

        void bind(TreeNode node) {
            ViewBean bean = node.bean;
            binding.tvType.setText(viewTypeName(bean.type));
            binding.tvId.setText("@" + (bean.id == null ? "?" : bean.id));
            if (node.hasChildren) {
                binding.tvChildren.setVisibility(View.VISIBLE);
                binding.tvChildren.setText(getString(R.string.li_children_count, countChildren(node)));
            } else {
                binding.tvChildren.setVisibility(View.GONE);
            }
            binding.chevron.setVisibility(node.hasChildren ? View.VISIBLE : View.INVISIBLE);
            binding.chevron.setRotation(node.expanded ? 0f : -90f);
            binding.row.setPaddingRelative(
                    SketchwareUtil.dpToPx(12 + node.depth * 14),
                    binding.row.getPaddingTop(),
                    SketchwareUtil.dpToPx(12),
                    binding.row.getPaddingBottom());

            binding.detailsCard.setVisibility(node.expanded ? View.VISIBLE : View.GONE);
            if (node.expanded) {
                binding.detailsContainer.removeAllViews();
                addDetails(binding.detailsContainer, bean);
            }

            binding.row.setOnClickListener(v -> {
                node.expanded = !node.expanded;
                adapter.rebuild();
            });
        }

        private int countChildren(TreeNode parent) {
            int count = 0;
            boolean afterParent = false;
            for (TreeNode node : allNodes) {
                if (afterParent && node.depth <= parent.depth) break;
                if (afterParent && node.depth == parent.depth + 1) count++;
                if (!afterParent && node.bean == parent.bean) afterParent = true;
            }
            return count;
        }
    }
}
