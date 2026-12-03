package com.besome.sketch.design;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;

import com.google.android.material.shape.MaterialShapeDrawable;
import com.google.android.material.shape.ShapeAppearanceModel;

import pro.sketchware.R;

/**
 * Dev Tools › Grid Overlay. A non-touchable dp grid over the whole screen
 * (white+black double lines, visible on any background) plus a small draggable
 * control bar to pick the cell size (8/16/32 dp) or remove the grid.
 */
public class GridOverlayService extends Service {

    public static final String ACTION_STOP =
            "com.besome.sketch.design.grid.STOP";

    private static final int NOTIFICATION_ID = 1004;
    private static final String CHANNEL_ID = "sketchware_devtools";

    private static final AtomicBooleanHolder running = new AtomicBooleanHolder();

    public static boolean isRunning() {
        return running.value;
    }

    public static Intent stopIntent(Context context) {
        Intent intent = new Intent(context, GridOverlayService.class);
        intent.setAction(ACTION_STOP);
        return intent;
    }

    private Handler mainHandler;
    private WindowManager windowManager;
    private GridGridView gridView;
    private LinearLayout controlBar;
    private WindowManager.LayoutParams gridParams;
    private WindowManager.LayoutParams barParams;
    private int screenWidth;
    private int screenHeight;
    private float density = 1f;
    private int cellDp = 16;
    private float downRawX;
    private float downRawY;
    private int downWindowX;
    private int downWindowY;

    private static final class AtomicBooleanHolder {
        volatile boolean value;
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopOverlay();
            return START_NOT_STICKY;
        }
        if (running.value) {
            return START_NOT_STICKY;
        }
        running.value = true;
        density = getResources().getDisplayMetrics().density;
        screenWidth = getResources().getDisplayMetrics().widthPixels;
        screenHeight = getResources().getDisplayMetrics().heightPixels;
        mainHandler = new Handler();

        int fgsType = Build.VERSION.SDK_INT >= 34
                ? ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE : 0;
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), fgsType);

        addViews();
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
        PendingIntent stopAction = PendingIntent.getService(this, 3, stopIntent(this),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_mtrl_grid)
                .setContentTitle(getString(R.string.go_notification_title))
                .setContentText(getString(R.string.go_notification_text))
                .setOngoing(true)
                .addAction(0, getString(R.string.cp_stop_action), stopAction)
                .build();
    }

    private void addViews() {
        windowManager = getSystemService(WindowManager.class);

        gridView = new GridGridView(this);
        gridParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        windowManager.addView(gridView, gridParams);
        gridView.setCell(dp(cellDp));

        controlBar = new LinearLayout(this);
        controlBar.setOrientation(LinearLayout.HORIZONTAL);
        controlBar.setGravity(Gravity.CENTER_VERTICAL);
        MaterialShapeDrawable background = new MaterialShapeDrawable(
                ShapeAppearanceModel.builder().setAllCornerSizes(dp(20)).build());
        background.setFillColor(android.content.res.ColorStateList.valueOf(0xE6212121));
        controlBar.setBackground(background);
        controlBar.setPadding(dp(10), dp(6), dp(10), dp(6));

        TextView handle = controlLabel("≡", true);
        handle.setOnTouchListener((view, event) -> {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                downRawX = event.getRawX();
                downRawY = event.getRawY();
                downWindowX = barParams.x;
                downWindowY = barParams.y;
                return true;
            }
            if (action == MotionEvent.ACTION_MOVE) {
                barParams.x = clamp(downWindowX + Math.round(event.getRawX() - downRawX),
                        dp(8), screenWidth - dp(8) - controlBar.getWidth());
                barParams.y = clamp(downWindowY + Math.round(event.getRawY() - downRawY),
                        dp(8), screenHeight - dp(8) - controlBar.getHeight());
                try {
                    windowManager.updateViewLayout(controlBar, barParams);
                } catch (Exception ignored) {
                }
                return true;
            }
            return false;
        });
        controlBar.addView(handle);

        for (int size : new int[]{8, 16, 32}) {
            TextView option = controlLabel(String.valueOf(size), false);
            option.setOnClickListener(v -> setCell(size));
            controlBar.addView(option);
        }
        TextView close = controlLabel("✕", false);
        close.setOnClickListener(v -> stopOverlay());
        controlBar.addView(close);

        barParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        barParams.gravity = Gravity.TOP | Gravity.START;
        barParams.x = screenWidth / 2 - dp(70);
        barParams.y = dp(16);
        windowManager.addView(controlBar, barParams);
    }

    private TextView controlLabel(String text, boolean isHandle) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextColor(0xFFFFFFFF);
        label.setTextSize(isHandle ? 16f : 13f);
        label.setTypeface(android.graphics.Typeface.MONOSPACE,
                android.graphics.Typeface.BOLD);
        label.setPadding(dp(isHandle ? 4 : 10), dp(4), dp(isHandle ? 4 : 10), dp(4));
        label.setGravity(Gravity.CENTER);
        if (!isHandle) {
            label.setBackground(new MaterialShapeDrawable(
                    ShapeAppearanceModel.builder().setAllCornerSizes(dp(12)).build()));
            ((MaterialShapeDrawable) label.getBackground())
                    .setFillColor(android.content.res.ColorStateList.valueOf(0x33FFFFFF));
        }
        return label;
    }

    private void setCell(int dp) {
        cellDp = dp;
        gridView.setCell(dp(cellDp));
    }

    private void stopOverlay() {
        if (!running.value) {
            stopSelf();
            return;
        }
        running.value = false;
        if (gridView != null && gridView.isAttachedToWindow()) {
            try {
                windowManager.removeView(gridView);
            } catch (Exception ignored) {
            }
        }
        gridView = null;
        if (controlBar != null && controlBar.isAttachedToWindow()) {
            try {
                windowManager.removeView(controlBar);
            } catch (Exception ignored) {
            }
        }
        controlBar = null;
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override
    public void onDestroy() {
        stopOverlay();
        super.onDestroy();
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private int dp(int value) {
        return Math.round(value * density);
    }

    /** The dp grid: white and black 1px lines offset by one pixel so the grid
     * stays visible on light and dark backgrounds alike. */
    private static class GridGridView extends View {
        private final Paint whiteLine = new Paint();
        private final Paint blackLine = new Paint();
        private int cellPx;

        GridGridView(Context context) {
            super(context);
            whiteLine.setColor(0x40FFFFFF);
            whiteLine.setStrokeWidth(1);
            blackLine.setColor(0x54000000);
            blackLine.setStrokeWidth(1);
        }

        void setCell(int px) {
            cellPx = Math.max(dpGuard(px), 8);
            invalidate();
        }

        private static int dpGuard(int px) {
            return Math.max(px, 8);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (cellPx <= 0) return;
            for (int x = 0; x <= getWidth(); x += cellPx) {
                canvas.drawLine(x, 0, x, getHeight(), whiteLine);
                canvas.drawLine(x + 1, 0, x + 1, getHeight(), blackLine);
            }
            for (int y = 0; y <= getHeight(); y += cellPx) {
                canvas.drawLine(0, y, getWidth(), y, whiteLine);
                canvas.drawLine(0, y + 1, getWidth(), y + 1, blackLine);
            }
        }
    }
}
