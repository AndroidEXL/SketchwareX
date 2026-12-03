package com.besome.sketch.design;

import android.annotation.SuppressLint;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MenuItem;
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

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import a.a.a.jC;
import a.a.a.lC;
import a.a.a.yB;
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
        toolbar.inflateMenu(R.menu.menu_layout_inspector);
        toolbar.setOnMenuItemClickListener(this::onMenuItemClicked);

        RecyclerView recycler = findViewById(R.id.view_tree);
        recycler.setLayoutManager(new LinearLayoutManager(this));
        adapter = new TreeAdapter();
        recycler.setAdapter(adapter);

        new Thread(this::loadTree).start();
    }

    private boolean onMenuItemClicked(MenuItem item) {
        if (item.getItemId() == R.id.action_li_live) {
            requestLiveInspect();
            return true;
        }
        return false;
    }

    // ------------------------------------------------------------ live inspect

    private static final String ACTION_REQUEST =
            SketchInspectorContract.ACTION_REQUEST;
    private static final String ACTION_RESPONSE =
            SketchInspectorContract.ACTION_RESPONSE;
    private static final String EXTRA_REPLY_PACKAGE =
            SketchInspectorContract.EXTRA_REPLY_PACKAGE;
    private static final String EXTRA_TOKEN = SketchInspectorContract.EXTRA_TOKEN;
    private static final String EXTRA_JSON = SketchInspectorContract.EXTRA_JSON;

    /** Type-safe mirror of the constants inside the injected SketchInspector
     * class (the injected source is not on this app's compile classpath). */
    private static final class SketchInspectorContract {
        static final String ACTION_REQUEST = "pro.sketchware.devtools.INSPECT_REQUEST";
        static final String ACTION_RESPONSE = "pro.sketchware.devtools.INSPECT_RESPONSE";
        static final String EXTRA_REPLY_PACKAGE = "reply_pkg";
        static final String EXTRA_TOKEN = "token";
        static final String EXTRA_JSON = "json";
    }

    private final Handler liveHandler = new Handler(Looper.getMainLooper());
    private final AtomicBoolean liveBusy = new AtomicBoolean(false);
    private final LiveAdapter liveAdapter = new LiveAdapter();
    private BroadcastReceiver liveReceiver;
    private final List<LiveNode> liveNodes = new ArrayList<>();

    /** Asks the built, running project APK for its real view tree. The injected
     * SketchInspector class answers with a broadcast carrying measured
     * positions and sizes in px. */
    private void requestLiveInspect() {
        if (!liveBusy.compareAndSet(false, true)) {
            return; // a request is already in flight
        }
        String targetPackage = yB.c(lC.b(scId), "my_sc_pkg_name");
        if (targetPackage == null || targetPackage.isEmpty()) {
            liveBusy.set(false);
            SketchwareUtil.toastError(getString(R.string.li_live_failed));
            return;
        }
        String token = UUID.randomUUID().toString();
        liveReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (!token.equals(intent.getStringExtra(EXTRA_TOKEN))) {
                    return; // stale response from an earlier request
                }
                liveHandler.removeCallbacksAndMessages(null);
                String json = intent.getStringExtra(EXTRA_JSON);
                try {
                    unregisterReceiver(liveReceiver);
                } catch (Exception ignored) {
                }
                liveReceiver = null;
                liveBusy.set(false);
                if (json == null) {
                    SketchwareUtil.toastError(getString(R.string.li_live_failed));
                    return;
                }
                try {
                    parseLiveResult(new JSONObject(json));
                } catch (Exception badJson) {
                    SketchwareUtil.toastError(getString(R.string.li_live_failed));
                }
            }
        };
        IntentFilter filter = new IntentFilter(ACTION_RESPONSE);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(liveReceiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(liveReceiver, filter);
        }

        Intent request = new Intent(ACTION_REQUEST);
        request.setPackage(targetPackage);
        request.putExtra(EXTRA_REPLY_PACKAGE, getPackageName());
        request.putExtra(EXTRA_TOKEN, token);
        sendBroadcast(request);

        SketchwareUtil.toast(getString(R.string.li_live_waiting));
        liveHandler.postDelayed(() -> {
            if (liveReceiver != null) {
                try {
                    unregisterReceiver(liveReceiver);
                } catch (Exception ignored) {
                }
                liveReceiver = null;
            }
            liveBusy.set(false);
            SketchwareUtil.toastError(getString(R.string.li_live_failed));
        }, 8000);
    }

    /** Converts the received runtime JSON into the flat display list. */
    private void parseLiveResult(JSONObject result) {
        try {
            liveNodes.clear();
            JSONObject tree = result.optJSONObject("tree");
            if (tree != null) {
                buildLiveNodes(tree, 0);
            }
            String activity = result.optString("activity", "");
            ((MaterialToolbar) findViewById(R.id.toolbar)).setSubtitle(
                    activity.isEmpty() ? "live" : activity);
            ((RecyclerView) findViewById(R.id.view_tree)).setAdapter(liveAdapter);
            liveAdapter.rebuild();
            SketchwareUtil.toast(getString(R.string.li_live_success,
                    result.optString("pkg", "")));
        } catch (Exception e) {
            SketchwareUtil.toastError(getString(R.string.li_live_failed));
        }
    }

    private void buildLiveNodes(JSONObject node, int depth) {
        liveNodes.add(new LiveNode(node, depth));
        JSONArray children = node.optJSONArray("children");
        if (children != null) {
            for (int i = 0; i < children.length(); i++) {
                JSONObject child = children.optJSONObject(i);
                if (child != null) {
                    buildLiveNodes(child, depth + 1);
                }
            }
        }
    }

    private static class LiveNode {
        final JSONObject data;
        final int depth;
        boolean expanded;

        LiveNode(JSONObject data, int depth) {
            this.data = data;
            this.depth = depth;
        }

        String getClassName() {
            String cls = data.optString("cls", "View");
            int dot = cls.lastIndexOf('.');
            return dot >= 0 ? cls.substring(dot + 1) : cls;
        }

        boolean hasChildren() {
            return data.optJSONArray("children") != null;
        }

        int childCount() {
            JSONArray children = data.optJSONArray("children");
            return children == null ? 0 : children.length();
        }
    }

    private class LiveAdapter extends RecyclerView.Adapter<TreeViewHolder> {
        private final List<LiveNode> visible = new ArrayList<>();

        void rebuild() {
            visible.clear();
            appendExpanded(liveNodes, visible);
            notifyDataSetChanged();
        }

        private void appendExpanded(List<LiveNode> all, List<LiveNode> out) {
            for (LiveNode node : all) {
                out.add(node);
                if (node.hasChildren() && node.expanded) {
                    appendExpanded(childrenOf(all, node), out);
                }
            }
        }

        private List<LiveNode> childrenOf(List<LiveNode> all, LiveNode parent) {
            List<LiveNode> children = new ArrayList<>();
            boolean afterParent = false;
            for (LiveNode node : all) {
                if (afterParent && node.depth <= parent.depth) break;
                if (afterParent && node.depth == parent.depth + 1) children.add(node);
                if (!afterParent && node.data == parent.data) afterParent = true;
            }
            return children;
        }

        @NonNull
        @Override
        public TreeViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            ItemLayoutInspectorNodeBinding binding =
                    ItemLayoutInspectorNodeBinding.inflate(
                            LayoutInflater.from(parent.getContext()), parent, false);
            return new LiveTreeViewHolder(binding);
        }

        @Override
        public void onBindViewHolder(@NonNull TreeViewHolder holder, int position) {
            ((LiveTreeViewHolder) holder).bindLive(visible.get(position));
        }

        @Override
        public int getItemCount() {
            return visible.size();
        }
    }

    private class LiveTreeViewHolder extends TreeViewHolder {
        LiveTreeViewHolder(ItemLayoutInspectorNodeBinding binding) {
            super(binding);
        }

        void bindLive(LiveNode node) {
            JSONObject data = node.data;
            binding.tvType.setText(node.getClassName());
            String id = data.optString("id", null);
            binding.tvId.setText(id == null || id.isEmpty()
                    ? getString(R.string.li_no_id) : "@" + id);
            if (node.hasChildren()) {
                binding.tvChildren.setVisibility(View.VISIBLE);
                binding.tvChildren.setText(getString(R.string.li_children_count,
                        node.childCount()));
            } else {
                binding.tvChildren.setVisibility(View.GONE);
            }
            binding.chevron.setVisibility(node.hasChildren() ? View.VISIBLE : View.INVISIBLE);
            binding.chevron.setRotation(node.expanded ? 0f : -90f);
            binding.row.setPaddingRelative(
                    SketchwareUtil.dpToPx(12 + node.depth * 14),
                    binding.row.getPaddingTop(),
                    SketchwareUtil.dpToPx(12),
                    binding.row.getPaddingBottom());

            binding.detailsCard.setVisibility(node.expanded ? View.VISIBLE : View.GONE);
            if (node.expanded) {
                binding.detailsContainer.removeAllViews();
                bindLiveDetails(binding.detailsContainer, node);
            }

            binding.row.setOnClickListener(v -> {
                node.expanded = !node.expanded;
                liveAdapter.rebuild();
            });
        }

        private void bindLiveDetails(ViewGroup container, LiveNode node) {
            JSONObject data = node.data;
            float density = (float) data.optDouble("density", 1.0);
            addDetail(container, "class", data.optString("cls", ""));
            int w = data.optInt("w"), h = data.optInt("h");
            addDetail(container, "measured", pxToDp(w, density) + " × "
                    + pxToDp(h, density) + " dp  (" + w + " × " + h + " px)");
            int x = data.optInt("x"), y = data.optInt("y");
            addDetail(container, "position", pxToDp(x, density) + ", "
                    + pxToDp(y, density) + " dp");
            addDetail(container, "visibility", data.optString("vis", "visible"));
            if (data.has("alpha")) {
                addDetail(container, "alpha", String.valueOf(data.optDouble("alpha")));
            }
            JSONArray pad = data.optJSONArray("pad");
            if (pad != null && pad.length() == 4 && (pad.optInt(0) != 0 || pad.optInt(1) != 0
                    || pad.optInt(2) != 0 || pad.optInt(3) != 0)) {
                addDetail(container, "padding", pad.optInt(0) + " · " + pad.optInt(1)
                        + " · " + pad.optInt(2) + " · " + pad.optInt(3) + " px");
            }
            String text = data.optString("text", null);
            if (text != null && !text.isEmpty()) {
                addDetail(container, "text", "\"" + text + "\"");
            }
        }

        private static String pxToDp(int px, float density) {
            return String.format("%.0f", px / density);
        }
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
