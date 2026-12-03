package pro.sketchware.activities.main.fragments.projects_store;

import android.os.Bundle;
import android.content.Context;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Button;
import android.widget.TextView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;

import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.LinearSnapHelper;
import androidx.recyclerview.widget.RecyclerView;
import androidx.recyclerview.widget.SnapHelper;

import com.google.android.material.transition.MaterialFadeThrough;

import pro.sketchware.BuildConfig;
import pro.sketchware.R;
import pro.sketchware.activities.main.fragments.projects_store.adapters.StorePagerProjectsAdapter;
import pro.sketchware.activities.main.fragments.projects_store.adapters.StoreProjectsAdapter;
import pro.sketchware.activities.main.fragments.projects_store.api.SketchubAPI;
import pro.sketchware.activities.main.fragments.projects_store.classes.CenterZoomListener;
import pro.sketchware.databinding.FragmentProjectsStoreBinding;
import pro.sketchware.utility.UI;

public class ProjectsStoreFragment extends Fragment {
    private FragmentProjectsStoreBinding binding;
    private SketchubAPI sketchubAPI;
    private int page = 1;
    private int totalPages = 1;
    private String query = "";
    private int requestVersion = 0;
    private TextView pageLabel;
    private RecyclerView searchResults;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setEnterTransition(new MaterialFadeThrough());
        setReturnTransition(new MaterialFadeThrough());
        setExitTransition(new MaterialFadeThrough());
        setReenterTransition(new MaterialFadeThrough());
    }

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        binding = FragmentProjectsStoreBinding.inflate(inflater, container, false);
        String key = requireContext().getSharedPreferences("sketchub", Context.MODE_PRIVATE)
                .getString("api_key", BuildConfig.SKETCHUB_API_KEY);
        sketchubAPI = new SketchubAPI(key);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        setupRecyclerView(binding.editorsChoiceProjectsRecyclerView);
        setupSearch();
        String key = requireContext().getSharedPreferences("sketchub", Context.MODE_PRIVATE)
                .getString("api_key", BuildConfig.SKETCHUB_API_KEY);
        if (key == null || key.trim().isEmpty() || "null".equals(key)) {
            pageLabel.setText(R.string.sketchub_key_required);
            promptKey();
        } else {
            fetchData();
        }

        UI.addSystemWindowInsetToPadding(binding.textEditorsChoice, true, false, true, false);
        UI.addSystemWindowInsetToPadding(binding.editorsChoiceProjectsRecyclerView, true, false, true, false);
        UI.addSystemWindowInsetToPadding(binding.textRecent, true, false, true, false);
        UI.addSystemWindowInsetToPadding(binding.recentProjectsRecyclerView, true, false, true, false);
        UI.addSystemWindowInsetToPadding(binding.textMostDownloaded, true, false, true, false);
        UI.addSystemWindowInsetToPadding(binding.mostDownloadedProjectsRecyclerView, true, false, true, true);
        UI.addSystemWindowInsetToMargin(binding.cardWarning, true, false, true, false);
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null; // avoid memory leaks
    }

    private void setupRecyclerView(RecyclerView recyclerView) {
        LinearLayoutManager layoutManager = new LinearLayoutManager(getContext(), LinearLayoutManager.HORIZONTAL, false);
        recyclerView.setLayoutManager(layoutManager);

        SnapHelper snapHelper = new LinearSnapHelper();
        snapHelper.attachToRecyclerView(recyclerView);

        recyclerView.addOnScrollListener(new CenterZoomListener());

        recyclerView.setClipToPadding(false);
        recyclerView.setClipChildren(false);

        ViewParent parent = recyclerView.getParent();
        if (parent instanceof ViewGroup) {
            ((ViewGroup) parent).setClipChildren(false);
            ((ViewGroup) parent).setClipToPadding(false);
        }
    }

    private void setupSearch() {
        Context context = requireContext();
        LinearLayout container = (LinearLayout) binding.cardWarning.getParent();
        LinearLayout controls = new LinearLayout(context);
        controls.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        controls.setPadding(pad, pad, pad, 0);
        LinearLayout search = new LinearLayout(context);
        EditText input = new EditText(context);
        input.setSingleLine(true);
        input.setHint(R.string.sketchub_search_hint);
        search.addView(input, new LinearLayout.LayoutParams(0, -2, 1));
        Button find = new Button(context);
        find.setText(R.string.sketchub_search);
        search.addView(find);
        controls.addView(search);
        Button keyButton = new Button(context);
        keyButton.setText(R.string.sketchub_change_key);
        keyButton.setOnClickListener(v -> promptKey());
        controls.addView(keyButton);
        searchResults = new RecyclerView(context);
        searchResults.setLayoutManager(new LinearLayoutManager(context));
        searchResults.setNestedScrollingEnabled(false);
        controls.addView(searchResults);
        LinearLayout paging = new LinearLayout(context);
        Button previous = new Button(context);
        previous.setText(R.string.sketchub_previous);
        Button next = new Button(context);
        next.setText(R.string.sketchub_next);
        pageLabel = new TextView(context);
        paging.addView(previous);
        paging.addView(pageLabel, new LinearLayout.LayoutParams(0, -2, 1));
        paging.addView(next);
        controls.addView(paging);
        container.addView(controls, 1);
        find.setOnClickListener(v -> { query = input.getText().toString().trim(); page = 1; search(); });
        previous.setOnClickListener(v -> { if (page > 1) { page--; search(); } });
        next.setOnClickListener(v -> { if (page < totalPages) { page++; search(); } });
        binding.cardWarning.setVisibility(View.GONE);
    }

    private void promptKey() {
        EditText input = new EditText(requireContext());
        input.setSingleLine(true);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.sketchub_change_key).setMessage(R.string.sketchub_key_info)
                .setView(input).setNegativeButton(R.string.common_word_cancel, null)
                .setPositiveButton(R.string.common_word_save, (d, w) -> {
                    String key = input.getText().toString().trim();
                    if (key.isEmpty()) return;
                    requireContext().getSharedPreferences("sketchub", Context.MODE_PRIVATE).edit().putString("api_key", key).remove("guest_token").apply();
                    sketchubAPI = new SketchubAPI(key);
                    fetchData();
                }).show();
    }

    private void search() {
        final int version = ++requestVersion;
        pageLabel.setText(getString(R.string.sketchub_loading));
        sketchubAPI.searchProjects(query, page, result -> {
            if (binding == null || getActivity() == null || version != requestVersion) return;
            if (result == null || !"success".equalsIgnoreCase(result.getStatus()) || result.getProjects() == null) {
                pageLabel.setText(R.string.sketchub_load_failed);
                return;
            }
            try { totalPages = Math.max(1, Integer.parseInt(result.getTotalPages())); }
            catch (Exception ignored) { totalPages = 1; }
            pageLabel.setText(getString(R.string.sketchub_page, page, totalPages));
            searchResults.setAdapter(new StoreProjectsAdapter(result.getProjects(), requireActivity()));
        });
    }

    private void fetchData() {
        if (binding == null || getActivity() == null) return;
        var activity = getActivity();
        sketchubAPI.getEditorsChoicerProjects(1, model -> {
            if (binding != null && isAdded() && model != null && model.getProjects() != null)
                binding.editorsChoiceProjectsRecyclerView.setAdapter(new StorePagerProjectsAdapter(model.getProjects(), activity));
        });
        sketchubAPI.getMostDownloadedProjects(1, model -> {
            if (binding != null && isAdded() && model != null && model.getProjects() != null)
                binding.mostDownloadedProjectsRecyclerView.setAdapter(new StoreProjectsAdapter(model.getProjects(), activity));
        });
        sketchubAPI.getRecentProjects(1, model -> {
            if (binding != null && isAdded() && model != null && model.getProjects() != null)
                binding.recentProjectsRecyclerView.setAdapter(new StoreProjectsAdapter(model.getProjects(), activity));
        });
        search();
    }
}
