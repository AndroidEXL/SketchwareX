package com.besome.sketch.design;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;

import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicBoolean;

import pro.sketchware.R;

/**
 * Dev Tools › Color Picker floating lens. Captures the screen with
 * MediaProjection, shows a big circular magnifier with a small grey ball
 * hanging below it — the ball marks the pixel that gets sampled. Dragging
 * moves the lens; a long-press on the colour chip copies the hex.
 */
public class ColorPickerService extends Service {

    public static final String ACTION_STOP =
            "com.besome.sketch.design.colorpicker.STOP";

    private static final int NOTIFICATION_ID = 1002;
    private static final String CHANNEL_ID = "sketchware_devtools";
    private static final long SAMPLE_INTERVAL_MS = 32;
    private static final int SOURCE_REGION = 56; // magnified square, in screen px
    private static final long COPY_LONG_PRESS_MS = 600;
    private static final float LONG_PRESS_SLOP_DP = 14f;

    private static final AtomicBoolean running = new AtomicBoolean(false);

    public static boolean isRunning() {
        return running.get();
    }

    public static Intent stopIntent(Context context) {
        Intent intent = new Intent(context, ColorPickerService.class);
        intent.setAction(ACTION_STOP);
        return intent;
    }

    private MediaProjection projection;
    private VirtualDisplay virtualDisplay;
    private ImageReader imageReader;
    private Image latestFrame;
    private final Object imageLock = new Object();
    private HandlerThread captureThread;
    private Handler captureHandler;
    private final Handler mainHandler = new Handler();
    private WindowManager windowManager;
    private LoupeView loupeView;
    private WindowManager.LayoutParams layoutParams;
    private int screenWidth;
    private int screenHeight;
    private float density = 1f;
    private long lastSampleAt;

    /* drag + long-press bookkeeping */
    private float downRawX;
    private float downRawY;
    private int downWindowX;
    private int downWindowY;
    private boolean longPressArmed;

    private final Runnable copyRunnable = this::copyColor;

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopPicker();
            return START_NOT_STICKY;
        }
        if (running.get()) {
            return START_NOT_STICKY;
        }
        if (intent == null || intent.getExtras() == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        int resultCode = intent.getIntExtra("code", 0);
        Intent data = intent.getParcelableExtra("data");
        if (data == null) {
            stopSelf();
            return START_NOT_STICKY;
        }

        running.set(true);
        density = getResources().getDisplayMetrics().density;
        screenWidth = getResources().getDisplayMetrics().widthPixels;
        screenHeight = getResources().getDisplayMetrics().heightPixels;

        MediaProjectionManager manager = getSystemService(MediaProjectionManager.class);
        try {
            projection = manager.getMediaProjection(resultCode, data);
        } catch (Exception e) {
            stopPicker();
            return START_NOT_STICKY;
        }
        projection.registerCallback(new MediaProjection.Callback() {
            @Override
            public void onStop() {
                stopPicker();
            }
        }, mainHandler);

        int fgsType = Build.VERSION.SDK_INT >= 29
                ? android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION : 0;
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), fgsType);

        setupCapture();
        addOverlay();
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
        PendingIntent stopAction = PendingIntent.getService(this, 1, stopIntent(this),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_mtrl_pick_color)
                .setContentTitle(getString(R.string.cp_notification_title))
                .setContentText(getString(R.string.cp_notification_text))
                .setOngoing(true)
                .addAction(0, getString(R.string.cp_stop_action), stopAction)
                .build();
    }

    private void setupCapture() {
        captureThread = new HandlerThread("SketchwareColorPicker");
        captureThread.start();
        captureHandler = new Handler(captureThread.getLooper());
        imageReader = ImageReader.newInstance(screenWidth, screenHeight,
                PixelFormat.RGBA_8888, 3);
        imageReader.setOnImageAvailableListener(reader -> {
            Image frame = reader.acquireLatestImage();
            if (frame != null) {
                synchronized (imageLock) {
                    if (latestFrame != null) {
                        latestFrame.close();
                    }
                    latestFrame = frame;
                }
            }
        }, captureHandler);
        int dpi = getResources().getDisplayMetrics().densityDpi;
        virtualDisplay = projection.createVirtualDisplay("sketchware-color-picker",
                screenWidth, screenHeight, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader.getSurface(), null, captureHandler);
    }

    private void addOverlay() {
        windowManager = getSystemService(WindowManager.class);
        loupeView = new LoupeView(this);
        layoutParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        layoutParams.gravity = Gravity.TOP | Gravity.START;
        layoutParams.x = screenWidth / 2 - loupeView.getViewSize() / 2;
        layoutParams.y = screenHeight / 4;
        windowManager.addView(loupeView, layoutParams);

        loupeView.setOnTouchListener((view, event) -> {
            int action = event.getActionMasked();
            switch (action) {
                case MotionEvent.ACTION_DOWN:
                    downRawX = event.getRawX();
                    downRawY = event.getRawY();
                    downWindowX = layoutParams.x;
                    downWindowY = layoutParams.y;
                    longPressArmed = loupeView.isChipHit(event.getX(), event.getY());
                    if (longPressArmed) {
                        mainHandler.postDelayed(copyRunnable, COPY_LONG_PRESS_MS);
                    }
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (longPressArmed) {
                        float travel = (float) Math.hypot(
                                event.getRawX() - downRawX, event.getRawY() - downRawY);
                        if (travel > LONG_PRESS_SLOP_DP * density
                                || !loupeView.isChipHit(event.getX(), event.getY())) {
                            longPressArmed = false;
                            mainHandler.removeCallbacks(copyRunnable);
                        } else {
                            return true; // hold still on the chip: wait for the copy
                        }
                    }
                    dragBy(event.getRawX() - downRawX, event.getRawY() - downRawY);
                    sampleBall();
                    return true;
                default:
                    longPressArmed = false;
                    mainHandler.removeCallbacks(copyRunnable);
                    return true;
            }
        });
    }

    /** Moves the window by a drag delta, keeping the whole lens on screen. */
    private void dragBy(float dx, float dy) {
        int margin = dp(24);
        layoutParams.x = clamp(downWindowX + Math.round(dx),
                margin - loupeView.getViewSize() / 2,
                screenWidth - margin - loupeView.getViewSize() / 2);
        layoutParams.y = clamp(downWindowY + Math.round(dy),
                margin - dp(40),
                screenHeight - margin - dp(40) - loupeView.getBallBottomOffset());
        try {
            windowManager.updateViewLayout(loupeView, layoutParams);
        } catch (Exception ignored) {
        }
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    /** Screen coordinates of the small grey ball - the pixel that gets picked. */
    private int ballScreenX() {
        return layoutParams.x + loupeView.getBallCenterX();
    }

    private int ballScreenY() {
        return layoutParams.y + loupeView.getBallCenterY();
    }

    private void sampleBall() {
        sampleAt(ballScreenX(), ballScreenY());
    }

    private void sampleAt(int cx, int cy) {
        long now = System.currentTimeMillis();
        if (now - lastSampleAt < SAMPLE_INTERVAL_MS) {
            return;
        }
        lastSampleAt = now;
        Image frame;
        synchronized (imageLock) {
            frame = latestFrame;
            latestFrame = null;
        }
        if (frame == null) {
            return;
        }
        try {
            cx = Math.max(0, Math.min(screenWidth - 1, cx));
            cy = Math.max(0, Math.min(screenHeight - 1, cy));
            Image.Plane plane = frame.getPlanes()[0];
            ByteBuffer buffer = plane.getBuffer().duplicate();
            buffer.rewind();
            int pixelStride = plane.getPixelStride();
            int rowStride = plane.getRowStride();

            int half = SOURCE_REGION / 2;
            int left = Math.max(0, cx - half);
            int top = Math.max(0, cy - half);
            int width = Math.min(screenWidth, left + SOURCE_REGION) - left;
            int height = Math.min(screenHeight, top + SOURCE_REGION) - top;
            int[] pixels = new int[width * height];
            for (int row = 0; row < height; row++) {
                int base = (top + row) * rowStride + left * pixelStride;
                for (int col = 0; col < width; col++) {
                    int pos = base + col * pixelStride;
                    int r = buffer.get(pos) & 0xFF;
                    int g = buffer.get(pos + 1) & 0xFF;
                    int b = buffer.get(pos + 2) & 0xFF;
                    pixels[row * width + col] = 0xFF000000 | (r << 16) | (g << 8) | b;
                }
            }
            Bitmap region = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            region.setPixels(pixels, 0, width, 0, 0, width, height);

            int centerPos = cy * rowStride + cx * pixelStride;
            int color = 0xFF000000
                    | ((buffer.get(centerPos) & 0xFF) << 16)
                    | ((buffer.get(centerPos + 1) & 0xFF) << 8)
                    | (buffer.get(centerPos + 2) & 0xFF);
            loupeView.updateSample(region, color);
            mainHandler.post(loupeView::invalidate);
        } catch (Exception ignored) {
        } finally {
            frame.close();
        }
    }

    private void copyColor() {
        longPressArmed = false;
        String hex = loupeView.getHex();
        if (hex == null) {
            return;
        }
        ClipboardManager clipboard = getSystemService(ClipboardManager.class);
        clipboard.setPrimaryClip(ClipData.newPlainText("color", "#" + hex));
        Vibrator vibrator = getSystemService(Vibrator.class);
        if (vibrator != null && vibrator.hasVibrator()) {
            vibrator.vibrate(VibrationEffect.createOneShot(40,
                    VibrationEffect.DEFAULT_AMPLITUDE));
        }
        Toast.makeText(getApplicationContext(),
                getString(R.string.cp_copied, "#" + hex), Toast.LENGTH_SHORT).show();
    }

    private void stopPicker() {
        running.set(false);
        mainHandler.removeCallbacksAndMessages(null);
        if (loupeView != null && loupeView.isAttachedToWindow()) {
            try {
                windowManager.removeView(loupeView);
            } catch (Exception ignored) {
            }
        }
        loupeView = null;
        if (virtualDisplay != null) {
            try {
                virtualDisplay.release();
            } catch (Exception ignored) {
            }
            virtualDisplay = null;
        }
        if (imageReader != null) {
            try {
                imageReader.close();
            } catch (Exception ignored) {
            }
            imageReader = null;
        }
        synchronized (imageLock) {
            if (latestFrame != null) {
                latestFrame.close();
                latestFrame = null;
            }
        }
        if (projection != null) {
            try {
                projection.stop();
            } catch (Exception ignored) {
            }
            projection = null;
        }
        if (captureThread != null) {
            captureThread.quitSafely();
            captureThread = null;
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override
    public void onDestroy() {
        stopPicker();
        super.onDestroy();
    }

    private int dp(int value) {
        return Math.round(value * density);
    }

    /**
     * The floating lens: a big circular magnifier with a small grey ball hanging
     * below its bottom edge. The ball marks the sampled pixel; the magnifier
     * shows the zoomed area around it and holds the colour chip for copying.
     */
    private static class LoupeView extends View {
        private static final int VIEW_SIZE_DP = 220;
        private static final int RING_DP = 10;
        private static final int BALL_RADIUS_DP = 11;
        private static final int CHIP_WIDTH_DP = 150;
        private static final int CHIP_HEIGHT_DP = 42;

        private final Paint regionPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint shadowRingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint crossPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint crossShadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ballFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ballRingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ballShadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint chipPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint chipStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int viewSize;
        private final int ballRadiusPx;
        private final int totalHeight;
        private final RectF chipBounds = new RectF();

        private Bitmap region;
        private int color = 0xFF212121;
        private boolean hasColor;

        LoupeView(Context context) {
            super(context);
            float density = context.getResources().getDisplayMetrics().density;
            viewSize = Math.round(VIEW_SIZE_DP * density);
            ballRadiusPx = Math.round(BALL_RADIUS_DP * density);
            totalHeight = Math.round(viewSize / 2f + viewSize / 2f + 2 * ballRadiusPx
                    + 4 * density);
            regionPaint.setFilterBitmap(false);
            ringPaint.setStyle(Paint.Style.STROKE);
            ringPaint.setStrokeWidth(RING_DP * density);
            ringPaint.setColor(0xFFFFFFFF);
            shadowRingPaint.setStyle(Paint.Style.STROKE);
            shadowRingPaint.setStrokeWidth((RING_DP + 4) * density);
            shadowRingPaint.setColor(0x40000000);
            crossPaint.setStrokeWidth(2 * density);
            crossPaint.setColor(0xFFFFFFFF);
            crossShadowPaint.setStrokeWidth(4 * density);
            crossShadowPaint.setColor(0x66000000);
            ballFillPaint.setColor(0xFF9E9E9E);
            ballRingPaint.setStyle(Paint.Style.STROKE);
            ballRingPaint.setStrokeWidth(3 * density);
            ballRingPaint.setColor(0xFFFFFFFF);
            ballShadowPaint.setStyle(Paint.Style.STROKE);
            ballShadowPaint.setStrokeWidth(6 * density);
            ballShadowPaint.setColor(0x40000000);
            chipStrokePaint.setStyle(Paint.Style.STROKE);
            chipStrokePaint.setStrokeWidth(3 * density);
            chipStrokePaint.setColor(0xFFFFFFFF);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setTextSize(16 * density);
            textPaint.setFakeBoldText(true);
        }

        int getViewSize() {
            return viewSize;
        }

        /** Window-local x of the sampling ball. */
        int getBallCenterX() {
            return viewSize / 2;
        }

        /** Window-local y of the sampling ball. */
        int getBallCenterY() {
            return viewSize / 2 + viewSize / 2 + ballRadiusPx;
        }

        /** Extra space below the circle that the ball occupies. */
        int getBallBottomOffset() {
            return getBallCenterY() + ballRadiusPx;
        }

        void updateSample(Bitmap sampled, int pickedColor) {
            if (region != null && region != sampled) {
                region.recycle();
            }
            region = sampled;
            color = pickedColor;
            hasColor = true;
        }

        String getHex() {
            return hasColor ? String.format("%06X", color & 0xFFFFFF) : null;
        }

        boolean isChipHit(float x, float y) {
            return chipBounds.contains(x, y);
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            setMeasuredDimension(viewSize, totalHeight);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float density = getResources().getDisplayMetrics().density;
            float cx = viewSize / 2f;
            float cy = viewSize / 2f;
            float outerRadius = viewSize / 2f - 6 * density;
            float contentRadius = outerRadius - RING_DP * density / 2f;

            canvas.drawCircle(cx, cy, outerRadius + 2 * density, shadowRingPaint);
            canvas.drawCircle(cx, cy, outerRadius, ringPaint);

            int save = canvas.save();
            try {
                android.graphics.Path circle = new android.graphics.Path();
                circle.addCircle(cx, cy, contentRadius, android.graphics.Path.Direction.CW);
                canvas.clipPath(circle);
                if (region != null) {
                    /* The region bitmap holds exactly SOURCE_REGION px around the
                     * sampled ball; stretch it over the whole circle (nearest
                     * neighbour for the pixelated loupe look). */
                    canvas.drawBitmap(region, null,
                            new RectF(cx - contentRadius, cy - contentRadius,
                                    cx + contentRadius, cy + contentRadius),
                            regionPaint);
                } else {
                    canvas.drawColor(0x66000000);
                }
            } finally {
                canvas.restoreToCount(save);
            }

            /* crosshair over the sampled centre */
            float arm = 20 * density;
            canvas.drawLine(cx - arm, cy, cx + arm, cy, crossShadowPaint);
            canvas.drawLine(cx, cy - arm, cx, cy + arm, crossShadowPaint);
            canvas.drawLine(cx - arm, cy, cx + arm, cy, crossPaint);
            canvas.drawLine(cx, cy - arm, cx, cy + arm, crossPaint);

            /* the sampling ball, hanging below the circle */
            float ballY = getBallCenterY();
            canvas.drawCircle(cx, ballY, ballRadiusPx + 3 * density, ballShadowPaint);
            canvas.drawCircle(cx, ballY, ballRadiusPx, ballFillPaint);
            canvas.drawCircle(cx, ballY, ballRadiusPx, ballRingPaint);

            if (hasColor) {
                String hex = getHex();
                float chipWidth = CHIP_WIDTH_DP * density;
                float chipHeight = CHIP_HEIGHT_DP * density;
                float chipTop = cy + contentRadius - chipHeight - 14 * density;
                chipBounds.set(cx - chipWidth / 2, chipTop,
                        cx + chipWidth / 2, chipTop + chipHeight);
                chipPaint.setColor(color);
                canvas.drawRoundRect(chipBounds, 12 * density, 12 * density, chipPaint);
                canvas.drawRoundRect(chipBounds, 12 * density, 12 * density, chipStrokePaint);
                int luminance = (int) (0.299 * ((color >> 16) & 0xFF)
                        + 0.587 * ((color >> 8) & 0xFF) + 0.114 * (color & 0xFF));
                textPaint.setColor(luminance > 140 ? 0xFF000000 : 0xFFFFFFFF);
                float textY = chipBounds.centerY() - (textPaint.descent()
                        + textPaint.ascent()) / 2f;
                canvas.drawText("#" + hex, cx, textY, textPaint);
            } else {
                chipBounds.setEmpty();
            }
        }
    }
}
