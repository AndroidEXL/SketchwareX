package com.besome.sketch.design;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.core.content.ContextCompat;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;

import mod.hey.studios.util.Helper;
import pro.sketchware.R;

/**
 * Dev Tools › Grid Overlay control page: grants the overlay permission and
 * shows/hides the non-touchable dp grid.
 */
public class GridOverlayActivity extends BaseAppCompatActivity {

    private TextView overlayStatus;
    private MaterialButton toggleButton;
    private ActivityResultLauncher<Intent> overlayLauncher;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_devtools_toggle);

        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setTitle(R.string.go_title);
        toolbar.setNavigationOnClickListener(Helper.getBackPressedClickListener(this));

        overlayStatus = findViewById(R.id.tv_overlay_status);
        toggleButton = findViewById(R.id.btn_toggle);
        toggleButton.setOnClickListener(v -> onToggleButton());
        ((TextView) findViewById(R.id.tv_hint)).setText(R.string.go_hint);

        overlayLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(),
                result -> refreshStates());
    }

    @Override
    public void onResume() {
        super.onResume();
        refreshStates();
    }

    private void refreshStates() {
        boolean overlayOk = Settings.canDrawOverlays(this);
        overlayStatus.setText(overlayOk
                ? getString(R.string.cp_state_granted) : getString(R.string.cp_state_missing));
        overlayStatus.setTextColor(ContextCompat.getColor(this, overlayOk
                ? android.R.color.holo_green_dark : android.R.color.holo_red_dark));

        boolean running = GridOverlayService.isRunning();
        toggleButton.setText(running ? R.string.go_stop : R.string.go_start);
    }

    private void onToggleButton() {
        if (GridOverlayService.isRunning()) {
            startService(GridOverlayService.stopIntent(this));
            refreshStates();
            return;
        }
        if (!Settings.canDrawOverlays(this)) {
            overlayLauncher.launch(new Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
            return;
        }
        startForegroundService(new Intent(this, GridOverlayService.class));
        finish();
    }
}
