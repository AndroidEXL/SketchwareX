package com.besome.sketch.design;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.WindowManager;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;

import com.google.android.material.shape.MaterialShapeDrawable;
import com.google.android.material.shape.ShapeAppearanceModel;

import org.json.JSONObject;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import pro.sketchware.R;

/**
 * Dev Tools › Performance Monitor. A small draggable floating chip showing
 * RAM and FPS of the built, running (debug) app. The injected
 * SketchInspector class answers a periodic PERF_REQUEST broadcast.
 */
public class PerfMonitorService extends Service {

    public static final String ACTION_STOP =
            "com.besome.sketch.design.perfmon.STOP";
    private static final String ACTION_PERF_REQUEST =
            "pro.sketchware.devtools.PERF_REQUEST";
    private static final String ACTION_RESPONSE =
            "pro.sketchware.devtools.INSPECT_RESPONSE";
    private static final String EXTRA_REPLY_PACKAGE = "reply_pkg";
    private static final String EXTRA_TOKEN = "token";
    private static final String EXTRA_JSON = "json";

    private static final int NOTIFICATION_ID = 1003;
    private static final String CHANNEL_ID = "sketchware_devtools";
    private static final long SAMPLE_MS = 1000;
    private static final long STALL_MS = 3000;
    private static final long STOP_LONG_PRESS_MS = 600;
    private static final float LONG_PRESS_SLOP_DP = 14f;

    private static final AtomicBoolean running = new AtomicBoolean(false);

    public static boolean isRunning() {
        return running.get();
    }

    public static Intent stopIntent(Context context) {
        Intent intent = new Intent(context, PerfMonitorService.class);
        intent.setAction(ACTION_STOP);
        return intent;
    }

    private Handler mainHandler;
    private WindowManager windowManager;
    private TextView chip;
    private WindowManager.LayoutParams layoutParams;
    private BroadcastReceiver receiver;
    private String targetPackage;
    private int screenWidth;
    private int screenHeight;
    private float density = 1f;
    private float downRawX;
    private float downRawY;
    private int downWindowX;
    private int downWindowY;
    private long downAt;
    private long lastResponseAt;
    private String pendingToken;

    private final Runnable sampleRunnable = new Runnable() {
        @Override
        public void run() {
            sample();
            mainHandler.postDelayed(this, SAMPLE_MS);
        }
    };

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopMonitor();
            return START_NOT_STICKY;
        }
        if (running.get()) {
            return START_NOT_STICKY;
        }
        if (intent == null || intent.getStringExtra("pkg") == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        targetPackage = intent.getStringExtra("pkg");
        running.set(true);
        density = getResources().getDisplayMetrics().density;
        screenWidth = getResources().getDisplayMetrics().widthPixels;
        screenHeight = getResources().getDisplayMetrics().heightPixels;
        mainHandler = new Handler();

        int fgsType = Build.VERSION.SDK_INT >= 34
                ? ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE : 0;
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), fgsType);

        addOverlay();
        registerReceiver();
        mainHandler.post(sampleRunnable);
        return START_NOT_STICKY;
    }

    private Notification buildNotification() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            NotificationChannel channel = new NotificationChannel(CHANNEL_ID,
                    getString(R.string.cp_notification_channel),
                    NotificationManager.IMPORTANCE_LOW);
            channel.setShowBadge(false);
            nm.createNotificationChannel(channel);
        }
        PendingIntent stopAction = PendingIntent.getService(this, 2, stopIntent(this),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_mtrl_battery)
                .setContentTitle(getString(R.string.pm_notification_title))
                .setContentText(getString(R.string.pm_notification_text))
                .setOngoing(true)
                .addAction(0, getString(R.string.cp_stop_action), stopAction)
                .build();
    }

    private void addOverlay() {
        windowManager = getSystemService(WindowManager.class);
        chip = new TextView(this);
        chip.setText("… MB · … fps");
        chip.setTextColor(0xFFFFFFFF);
        chip.setTextSize(12f);
        chip.setTypeface(android.graphics.Typeface.MONOSPACE);
        chip.setPadding(dp(12), dp(8), dp(12), dp(8));
        MaterialShapeDrawable background = new MaterialShapeDrawable(
                ShapeAppearanceModel.builder()
                        .setAllCornerSizes(dp(20))
                        .build());
        background.setFillColor(android.content.res.ColorStateList.valueOf(0xE6212121));
        chip.setBackground(background);

        layoutParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                android.graphics.PixelFormat.TRANSLUCENT);
        layoutParams.gravity = Gravity.TOP | Gravity.START;
        layoutParams.x = dp(16);
        layoutParams.y = dp(80);
        windowManager.addView(chip, layoutParams);

        chip.setOnTouchListener((view, event) -> {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                downRawX = event.getRawX();
                downRawY = event.getRawY();
                downWindowX = layoutParams.x;
                downWindowY = layoutParams.y;
                downAt = System.currentTimeMillis();
                return true;
            }
            if (action == MotionEvent.ACTION_MOVE) {
                layoutParams.x = clamp(downWindowX + Math.round(event.getRawX() - downRawX),
                        dp(8), screenWidth - dp(8) - chip.getWidth());
                layoutParams.y = clamp(downWindowY + Math.round(event.getRawY() - downRawY),
                        dp(8), screenHeight - dp(8) - chip.getHeight());
                try {
                    windowManager.updateViewLayout(chip, layoutParams);
                } catch (Exception ignored) {
                }
                return true;
            }
            if (action == MotionEvent.ACTION_UP) {
                boolean stationary = (float) Math.hypot(
                        event.getRawX() - downRawX, event.getRawY() - downRawY)
                        < LONG_PRESS_SLOP_DP * density;
                if (stationary && System.currentTimeMillis() - downAt >= STOP_LONG_PRESS_MS) {
                    Toast.makeText(getApplicationContext(),
                            getString(R.string.pm_stopped_toast), Toast.LENGTH_SHORT).show();
                    stopMonitor();
                }
                return true;
            }
            return true;
        });
    }

    private void registerReceiver() {
        receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                try {
                    if (pendingToken == null || !pendingToken.equals(intent.getStringExtra(EXTRA_TOKEN))) return;
                    String json = intent.getStringExtra(EXTRA_JSON);
                    if (json == null) {
                        return;
                    }
                    JSONObject result = new JSONObject(json);
                    int ramKb = result.optInt("ram_kb", -1);
                    int fps = result.optInt("fps", -1);
                    if (!targetPackage.equals(result.optString("pkg")) || ramKb < 0 || fps < 0) return;
                    pendingToken = null;
                    lastResponseAt = System.currentTimeMillis();
                    chip.setText(String.format("%d MB · %d fps",
                            Math.max(1, Math.round(ramKb / 1024f)), fps));
                } catch (Exception ignored) {
                }
            }
        };
        IntentFilter filter = new IntentFilter(ACTION_RESPONSE);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(receiver, filter);
        }
    }

    private void sample() {
        String token = UUID.randomUUID().toString();
        pendingToken = token;
        Intent request = new Intent(ACTION_PERF_REQUEST);
        request.setPackage(targetPackage);
        request.putExtra(EXTRA_REPLY_PACKAGE, getPackageName());
        request.putExtra(EXTRA_TOKEN, token);
        sendBroadcast(request);
        if (System.currentTimeMillis() - lastResponseAt > STALL_MS) {
            chip.setText(getString(R.string.pm_waiting_target));
        }
    }

    private void stopMonitor() {
        if (!running.compareAndSet(true, false)) {
            stopSelf();
            return;
        }
        if (mainHandler != null) {
            mainHandler.removeCallbacksAndMessages(null);
        }
        if (receiver != null) {
            try {
                unregisterReceiver(receiver);
            } catch (Exception ignored) {
            }
            receiver = null;
        }
        if (chip != null && chip.isAttachedToWindow()) {
            try {
                windowManager.removeView(chip);
            } catch (Exception ignored) {
            }
        }
        chip = null;
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override
    public void onDestroy() {
        stopMonitor();
        super.onDestroy();
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private int dp(int value) {
        return Math.round(value * density);
    }
}
