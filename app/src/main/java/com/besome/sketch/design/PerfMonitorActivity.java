package com.besome.sketch.design;

import android.app.Activity;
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

import a.a.a.lC;
import a.a.a.yB;
import mod.hey.studios.util.Helper;
import pro.sketchware.R;

/**
 * Dev Tools › Performance Monitor control page: grants the overlay
 * permission and starts/stops {@link PerfMonitorService} for the built,
 * running (debug) app of this project.
 */
public class PerfMonitorActivity extends BaseAppCompatActivity {

    private String scId;
    private TextView overlayStatus;
    private MaterialButton toggleButton;
    private ActivityResultLauncher<Intent> overlayLauncher;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_devtools_toggle);

        scId = getIntent().getStringExtra("sc_id");

        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setTitle(R.string.pm_title);
        toolbar.setNavigationOnClickListener(Helper.getBackPressedClickListener(this));

        overlayStatus = findViewById(R.id.tv_overlay_status);
        toggleButton = findViewById(R.id.btn_toggle);
        toggleButton.setOnClickListener(v -> onToggleButton());
        ((TextView) findViewById(R.id.tv_hint)).setText(R.string.pm_hint);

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

        boolean running = PerfMonitorService.isRunning();
        toggleButton.setText(running ? R.string.pm_stop : R.string.pm_start);
    }

    private void onToggleButton() {
        if (PerfMonitorService.isRunning()) {
            startService(PerfMonitorService.stopIntent(this));
            refreshStates();
            return;
        }
        if (!Settings.canDrawOverlays(this)) {
            overlayLauncher.launch(new Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
            return;
        }
        String targetPackage = yB.c(lC.b(scId), "my_sc_pkg_name");
        if (targetPackage == null || targetPackage.isEmpty()) {
            android.widget.Toast.makeText(this, R.string.pm_missing_package,
                    android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        Intent service = new Intent(this, PerfMonitorService.class);
        service.putExtra("pkg", targetPackage);
        ContextCompat.startForegroundService(this, service);
        finish();
    }
}
