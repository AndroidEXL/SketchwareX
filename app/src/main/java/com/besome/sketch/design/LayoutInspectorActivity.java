package com.besome.sketch.design;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.TextView;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;

import org.json.JSONObject;

import java.util.UUID;

import a.a.a.lC;
import a.a.a.yB;
import mod.hey.studios.util.Helper;
import pro.sketchware.R;

/** Controls inspection inside the running project, not its design-time XML. */
public class LayoutInspectorActivity extends BaseAppCompatActivity {
    private static final String ACTION_CONTROL = "pro.sketchware.devtools.INSPECT_CONTROL";
    private static final String ACTION_RESPONSE = "pro.sketchware.devtools.INSPECT_RESPONSE";
    private final Handler handler = new Handler(Looper.getMainLooper());
    private BroadcastReceiver receiver;
    private TextView status;
    private MaterialButton startButton;
    private MaterialButton stopButton;
    private String targetPackage;
    private String token;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_layout_inspector);
        String scId = getIntent().getStringExtra("sc_id");
        if (scId == null || scId.isEmpty()) { finish(); return; }
        targetPackage = yB.c(lC.b(scId), "my_sc_pkg_name");
        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setTitle(R.string.li_title);
        toolbar.setNavigationOnClickListener(Helper.getBackPressedClickListener(this));
        status = findViewById(R.id.li_debug_status);
        startButton = findViewById(R.id.li_debug_start);
        stopButton = findViewById(R.id.li_debug_stop);
        startButton.setOnClickListener(v -> sendControl("start"));
        stopButton.setOnClickListener(v -> sendControl("stop"));
        findViewById(R.id.li_open_app).setOnClickListener(v -> openProjectApp());
    }

    @Override public void onResume() {
        super.onResume();
        if (status != null) sendControl("status");
    }

    private void openProjectApp() {
        if (targetPackage == null || targetPackage.isEmpty()) {
            status.setText(R.string.li_debug_missing_package);
            return;
        }
        Intent launch = getPackageManager().getLaunchIntentForPackage(targetPackage);
        if (launch == null) {
            status.setText(R.string.li_debug_not_installed);
        } else {
            try { startActivity(launch); }
            catch (Exception e) { status.setText(R.string.li_debug_not_installed); }
        }
    }

    private void sendControl(String command) {
        clearPending();
        if (targetPackage == null || targetPackage.isEmpty()) {
            status.setText(R.string.li_debug_missing_package);
            return;
        }
        final String requestToken = UUID.randomUUID().toString();
        token = requestToken;
        receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                if (!requestToken.equals(intent.getStringExtra("token"))) return;
                try {
                    JSONObject response = new JSONObject(intent.getStringExtra("json"));
                    if (!targetPackage.equals(response.optString("pkg"))
                            || !response.has("inspector_enabled")) return;
                    boolean enabled = response.optBoolean("inspector_enabled");
                    clearPending();
                    status.setText(enabled ? R.string.li_debug_on : R.string.li_debug_off);
                } catch (Exception ignored) {
                    clearPending();
                    status.setText(R.string.li_debug_unavailable);
                }
            }
        };
        IntentFilter filter = new IntentFilter(ACTION_RESPONSE);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(receiver, filter);
        }
        Intent request = new Intent(ACTION_CONTROL).setPackage(targetPackage);
        request.putExtra("reply_pkg", getPackageName());
        request.putExtra("token", requestToken);
        request.putExtra("command", command);
        status.setText(R.string.li_debug_connecting);
        sendBroadcast(request);
        handler.postDelayed(() -> {
            if (!requestToken.equals(token)) return;
            clearPending();
            status.setText(R.string.li_debug_unavailable);
        }, 6000);
    }

    private void clearPending() {
        handler.removeCallbacksAndMessages(null);
        token = null;
        if (receiver != null) {
            try { unregisterReceiver(receiver); } catch (Exception ignored) { }
            receiver = null;
        }
    }

    @Override public void onDestroy() {
        clearPending();
        super.onDestroy();
    }
}
