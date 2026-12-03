package com.besome.sketch.design;

import android.app.Activity;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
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
 * Dev Tools › Color Picker. Grants the two permissions a floating screen
 * colour lens needs (display-over-other-apps + MediaProjection screen capture)
 * and starts/stops {@link ColorPickerService}.
 */
public class ColorPickerActivity extends BaseAppCompatActivity {

    private TextView overlayStatus;
    private TextView captureStatus;
    private MaterialButton startButton;
    private ActivityResultLauncher<Intent> overlayLauncher;
    private ActivityResultLauncher<Intent> captureLauncher;
    private int pendingCaptureCode;
    private Intent pendingCaptureData;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_color_picker);

        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setTitle(R.string.cp_title);
        toolbar.setNavigationOnClickListener(Helper.getBackPressedClickListener(this));

        overlayStatus = findViewById(R.id.tv_overlay_status);
        captureStatus = findViewById(R.id.tv_capture_status);
        startButton = findViewById(R.id.btn_start_picker);
        startButton.setOnClickListener(v -> onPickerButton());

        overlayLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(),
                result -> refreshStates());
        captureLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(),
                result -> {
                    if (result.getResultCode() == Activity.RESULT_OK
                            && result.getData() != null) {
                        startServiceWith(result.getResultCode(), result.getData());
                    }
                    refreshStates();
                });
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

        boolean running = ColorPickerService.isRunning();
        captureStatus.setText(running
                ? getString(R.string.cp_state_running) : getString(R.string.cp_state_idle));
        startButton.setText(running
                ? R.string.cp_stop : R.string.cp_start);
    }

    private void onPickerButton() {
        if (ColorPickerService.isRunning()) {
            startService(ColorPickerService.stopIntent(this));
            refreshStates();
            return;
        }
        if (!Settings.canDrawOverlays(this)) {
            Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            overlayLauncher.launch(intent);
            return;
        }
        MediaProjectionManager manager =
                getSystemService(MediaProjectionManager.class);
        captureLauncher.launch(manager.createScreenCaptureIntent());
    }

    private void startServiceWith(int resultCode, Intent data) {
        pendingCaptureCode = resultCode;
        pendingCaptureData = data;
        Intent service = new Intent(this, ColorPickerService.class);
        service.putExtra("code", resultCode);
        service.putExtra("data", data);
        ContextCompat.startForegroundService(this, service);
        refreshStates();
    }
}
