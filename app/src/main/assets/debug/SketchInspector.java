package <?package_name?>;

import android.app.Activity;
import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.os.Build;
import android.os.Bundle;
import android.util.DisplayMetrics;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Injected by Sketchware Pro (Dev Tools). Answers live layout-inspection
 * requests from the Sketchware IDE with the real, measured view tree of the
 * running app. Its initializer provider is added only to debug exports;
 * non-debuggable release builds do not install the receiver.
 */
public class SketchInspector {

    public static final String ACTION_REQUEST =
            "pro.sketchware.devtools.INSPECT_REQUEST";
    public static final String ACTION_RESPONSE =
            "pro.sketchware.devtools.INSPECT_RESPONSE";

    private static final String EXTRA_REPLY_PACKAGE = "reply_pkg";
    private static final String EXTRA_TOKEN = "token";
    private static final String EXTRA_JSON = "json";
    private static final String EXTRA_ERROR = "error";
    public static final String ACTION_PERF_REQUEST =
            "pro.sketchware.devtools.PERF_REQUEST";
    public static final String ACTION_CONTROL =
            "pro.sketchware.devtools.INSPECT_CONTROL";
    private static final int MAX_DEPTH = 40;
    private static final int MAX_CHILDREN = 300;

    private static Activity resumedActivity;
    private static boolean activityResumed;
    private static boolean inspectorEnabled;
    private static InspectorOverlay inspectorOverlay;
    private static volatile long frameCountSinceLastSample;
    private static volatile long lastPerfSampleAt;
    private static boolean registered;
    private static final String IDE_PACKAGE = "<?inspector_ide_package?>";
    private static final java.util.Map<Activity, android.view.ViewTreeObserver.OnDrawListener>
            drawListeners = new java.util.WeakHashMap<>();

    /** Present in generated manifests only for the IDE's debug export. */
    public static class InitProvider extends ContentProvider {
        @Override public boolean onCreate() {
            Context context = getContext();
            if (context != null && context.getApplicationContext() instanceof Application) {
                registerInternal((Application) context.getApplicationContext());
            }
            return true;
        }
        @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
        @Override public String getType(Uri u) { return null; }
        @Override public Uri insert(Uri u, ContentValues v) { return null; }
        @Override public int delete(Uri u, String s, String[] a) { return 0; }
        @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
    }

    public static void register(final Application application) {
        if ((application.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            registerInternal(application);
        }
    }

    private static synchronized void registerInternal(final Application application) {
        if (registered) return;
        registered = true;
        lastPerfSampleAt = android.os.SystemClock.elapsedRealtime();
        application.registerActivityLifecycleCallbacks(
                new Application.ActivityLifecycleCallbacks() {
                    @Override
                    public void onActivityResumed(Activity activity) {
                        resumedActivity = activity;
                        activityResumed = true;
                        if (inspectorEnabled) showOverlay(activity);
                    }

                    @Override
                    public void onActivityPaused(Activity activity) {
                        if (resumedActivity == activity) activityResumed = false;
                    }

                    @Override
                    public void onActivityCreated(Activity activity, Bundle bundle) {
                        View decor = activity.getWindow().getDecorView();
                        android.view.ViewTreeObserver.OnDrawListener listener = () -> frameCountSinceLastSample++;
                        decor.getViewTreeObserver().addOnDrawListener(listener);
                        drawListeners.put(activity, listener);
                    }

                    @Override
                    public void onActivityStarted(Activity activity) {
                    }

                    @Override
                    public void onActivityStopped(Activity activity) {
                    }

                    @Override
                    public void onActivitySaveInstanceState(Activity activity, Bundle bundle) {
                    }

                    @Override
                    public void onActivityDestroyed(Activity activity) {
                        if (resumedActivity == activity) {
                            removeOverlay();
                            resumedActivity = null;
                            activityResumed = false;
                        }
                        android.view.ViewTreeObserver.OnDrawListener listener = drawListeners.remove(activity);
                        if (listener != null && activity.getWindow() != null) {
                            android.view.ViewTreeObserver observer = activity.getWindow().getDecorView().getViewTreeObserver();
                            if (observer.isAlive()) observer.removeOnDrawListener(listener);
                        }
                    }
                });

        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                try {
                    String replyPackage = intent.getStringExtra(EXTRA_REPLY_PACKAGE);
                    if (!IDE_PACKAGE.equals(replyPackage)) {
                        return;
                    }
                    JSONObject result = new JSONObject();
                    result.put("pkg", context.getPackageName());
                    if (ACTION_CONTROL.equals(intent.getAction())) {
                        String command = intent.getStringExtra("command");
                        if ("start".equals(command)) {
                            inspectorEnabled = true;
                            if (activityResumed && resumedActivity != null) showOverlay(resumedActivity);
                        } else if ("stop".equals(command)) {
                            inspectorEnabled = false;
                            removeOverlay();
                        }
                        result.put("inspector_enabled", inspectorEnabled);
                    } else if (ACTION_PERF_REQUEST.equals(intent.getAction())) {
                        android.os.Debug.MemoryInfo info = new android.os.Debug.MemoryInfo();
                        android.os.Debug.getMemoryInfo(info);
                        result.put("ram_kb", info.getTotalPss());
                        long now = android.os.SystemClock.elapsedRealtime();
                        long window = Math.max(1, now - lastPerfSampleAt);
                        result.put("fps", Math.round(
                                frameCountSinceLastSample * 1000.0 / window));
                        frameCountSinceLastSample = 0L;
                        lastPerfSampleAt = now;
                    } else {
                        DisplayMetrics metrics =
                                application.getResources().getDisplayMetrics();
                        result.put("density", metrics.density);
                        result.put("screenWidth", metrics.widthPixels);
                        result.put("screenHeight", metrics.heightPixels);
                        Activity activity = resumedActivity;
                        if (activity == null || activity.getWindow() == null) {
                            result.put(EXTRA_ERROR, "no resumed activity");
                        } else {
                            result.put("activity", activity.getClass().getName());
                            result.put("tree", describeView(
                                    activity.getWindow().getDecorView(), 0));
                        }
                    }
                    Intent response = new Intent(ACTION_RESPONSE);
                    response.setPackage(replyPackage);
                    response.putExtra(EXTRA_TOKEN, intent.getStringExtra(EXTRA_TOKEN));
                    response.putExtra(EXTRA_JSON, result.toString());
                    application.sendBroadcast(response);
                } catch (Exception e) {
                    // never crash the host app because of an inspection request
                }
            }
        };

        IntentFilter filter = new IntentFilter(ACTION_REQUEST);
        filter.addAction(ACTION_PERF_REQUEST);
        filter.addAction(ACTION_CONTROL);
        if (Build.VERSION.SDK_INT >= 33) {
            application.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            application.registerReceiver(receiver, filter);
        }
    }

    private static void removeOverlay() {
        if (inspectorOverlay != null) {
            android.view.ViewParent parent = inspectorOverlay.getParent();
            try {
                if (parent instanceof ViewGroup) ((ViewGroup) parent).removeView(inspectorOverlay);
            } catch (Exception ignored) { }
            inspectorOverlay = null;
        }
    }

    private static void showOverlay(final Activity activity) {
        if (activity == null || activity.isFinishing() || activity.getWindow() == null) return;
        final View decor = activity.getWindow().getDecorView();
        decor.post(new Runnable() {
            @Override public void run() {
                if (!inspectorEnabled || !activityResumed || resumedActivity != activity
                        || activity.isFinishing() || !(decor instanceof ViewGroup)) return;
                if (inspectorOverlay != null && inspectorOverlay.getParent() == decor) {
                    inspectorOverlay.bringToFront();
                    return;
                }
                removeOverlay();
                try {
                    InspectorOverlay overlay = new InspectorOverlay(activity);
                    ((ViewGroup) decor).addView(overlay, new ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                    inspectorOverlay = overlay;
                } catch (Exception e) {
                    inspectorEnabled = false;
                    android.util.Log.w("SketchInspector", "Could not attach inspector", e);
                }
            }
        });
    }

    /** Activity-local overlay: does not require SYSTEM_ALERT_WINDOW. */
    private static final class InspectorOverlay extends View {
        private static final int MAX_VIEWS = 800;
        private final Activity activity;
        private final android.graphics.Paint line = new android.graphics.Paint(3);
        private final android.graphics.Paint label = new android.graphics.Paint(3);
        private final android.graphics.Rect rect = new android.graphics.Rect();
        private final int[] origin = new int[2];
        private final int[] viewOrigin = new int[2];
        private View selected;
        private int drawn;
        private float touchDownX, touchDownY;

        InspectorOverlay(Activity activity) {
            super(activity);
            this.activity = activity;
            setClickable(true);
            setFocusable(false);
            line.setStyle(android.graphics.Paint.Style.STROKE);
            line.setStrokeWidth(dp(1.5f));
            label.setTextSize(dp(13));
        }

        private float dp(float value) {
            return value * getResources().getDisplayMetrics().density;
        }

        @Override protected void onDraw(android.graphics.Canvas canvas) {
            super.onDraw(canvas);
            if (!inspectorEnabled) return;
            getLocationOnScreen(origin);
            drawn = 0;
            View content = activity.findViewById(android.R.id.content);
            if (content != null) drawOutlines(canvas, content, 0);
            if (selected != null && selected.isShown() && visibleOnScreen(selected, rect)) {
                line.setColor(0xffffc107);
                line.setStrokeWidth(dp(3));
                canvas.drawRect(rect.left - origin[0], rect.top - origin[1],
                        rect.right - origin[0], rect.bottom - origin[1], line);
            }
            // A local escape hatch even if the IDE is no longer open.
            label.setStyle(android.graphics.Paint.Style.FILL);
            label.setColor(0xee18202b);
            float left = Math.max(0, getWidth() - dp(142));
            canvas.drawRoundRect(left, dp(6), getWidth() - dp(6), dp(42), dp(8), dp(8), label);
            label.setColor(android.graphics.Color.WHITE);
            canvas.drawText("DEBUG   STOP  ×", left + dp(10), dp(30), label);
            postInvalidateDelayed(250);
        }

        private boolean visibleOnScreen(View view, android.graphics.Rect out) {
            // getLocalVisibleRect respects parent clipping; convert to screen coordinates
            // explicitly so hit testing also works below the status bar or in a dialog.
            if (!view.getLocalVisibleRect(out)) return false;
            view.getLocationOnScreen(viewOrigin);
            out.offset(viewOrigin[0], viewOrigin[1]);
            return true;
        }

        private void drawOutlines(android.graphics.Canvas canvas, View view, int depth) {
            if (view == this || !view.isShown() || view.getAlpha() <= 0
                    || depth > 40 || drawn >= MAX_VIEWS) return;
            if (visibleOnScreen(view, rect) && view.getWidth() > 0 && view.getHeight() > 0) {
                line.setColor(0xbb00d9ff);
                line.setStrokeWidth(dp(1.5f));
                canvas.drawRect(rect.left - origin[0], rect.top - origin[1],
                        rect.right - origin[0], rect.bottom - origin[1], line);
                drawn++;
            }
            if (view instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) view;
                for (int i = 0; i < group.getChildCount() && drawn < MAX_VIEWS; i++) {
                    drawOutlines(canvas, group.getChildAt(i), depth + 1);
                }
            }
        }

        @Override public boolean onTouchEvent(android.view.MotionEvent event) {
            if (event.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) {
                touchDownX = event.getX();
                touchDownY = event.getY();
                return true;
            }
            if (event.getActionMasked() == android.view.MotionEvent.ACTION_UP) {
                if (Math.abs(event.getX() - touchDownX) > dp(12)
                        || Math.abs(event.getY() - touchDownY) > dp(12)) return true;
                if (event.getX() >= getWidth() - dp(142) && event.getY() <= dp(48)) {
                    inspectorEnabled = false;
                    removeOverlay();
                    return true;
                }
                View content = activity.findViewById(android.R.id.content);
                View hit = hitTest(content, (int) event.getRawX(), (int) event.getRawY(), 0);
                if (hit != null) {
                    selected = hit;
                    invalidate();
                    showDetails(hit);
                }
                return true;
            }
            return true;
        }

        private View hitTest(View view, int x, int y, int depth) {
            if (view == null || view == this || !view.isShown() || view.getAlpha() <= 0
                    || depth > 40 || !visibleOnScreen(view, rect) || !rect.contains(x, y)) return null;
            if (view instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) view;
                // Last drawn child first for overlapping views.
                for (int i = group.getChildCount() - 1; i >= 0; i--) {
                    View found = hitTest(group.getChildAt(i), x, y, depth + 1);
                    if (found != null) return found;
                }
            }
            return view;
        }

        private void showDetails(View view) {
            String id = "no id";
            if (view.getId() != View.NO_ID) {
                try { id = "@id/" + view.getResources().getResourceEntryName(view.getId()); }
                catch (Exception ignored) { id = String.valueOf(view.getId()); }
            }
            int[] pos = new int[2];
            view.getLocationOnScreen(pos);
            float density = getResources().getDisplayMetrics().density;
            if (density <= 0) density = 1;
            boolean arabic = "ar".equals(java.util.Locale.getDefault().getLanguage());
            String details = (arabic ? "النوع: " : "Class: ") + view.getClass().getName()
                    + (arabic ? "\nالمعرّف: " : "\nID: ") + id
                    + (arabic ? "\nالحجم: " : "\nSize: ") + Math.round(view.getWidth() / density) + " × "
                    + Math.round(view.getHeight() / density) + " dp  ("
                    + view.getWidth() + " × " + view.getHeight() + " px)"
                    + (arabic ? "\nالموقع: " : "\nPosition: ") + pos[0] + ", " + pos[1] + " px"
                    + (arabic ? "\nالحشو: " : "\nPadding: ") + view.getPaddingLeft() + ", " + view.getPaddingTop()
                    + ", " + view.getPaddingRight() + ", " + view.getPaddingBottom() + " px"
                    + (arabic ? "\nمفعّل: " : "\nEnabled: ") + view.isEnabled()
                    + (arabic ? "    قابل للضغط: " : "    Clickable: ") + view.isClickable();
            if (!activity.isFinishing()) {
                new android.app.AlertDialog.Builder(activity)
                        .setTitle("Layout Inspector")
                        .setMessage(details)
                        .setPositiveButton(android.R.string.ok, null)
                        .show();
            }
        }
    }

    private static JSONObject describeView(View view, int depth) throws Exception {
        JSONObject node = new JSONObject();
        node.put("cls", view.getClass().getName());
        int viewId = view.getId();
        if (viewId != View.NO_ID) {
            try {
                node.put("id", view.getResources().getResourceEntryName(viewId));
            } catch (Exception notFound) {
                node.put("id", String.valueOf(viewId));
            }
        }
        node.put("w", view.getWidth());
        node.put("h", view.getHeight());
        int[] xy = new int[2];
        view.getLocationOnScreen(xy);
        node.put("x", xy[0]);
        node.put("y", xy[1]);
        node.put("vis", view.getVisibility() == View.VISIBLE ? "visible"
                : view.getVisibility() == View.INVISIBLE ? "invisible" : "gone");
        if (view.getAlpha() < 1f) {
            node.put("alpha", view.getAlpha());
        }
        node.put("pad", new JSONArray()
                .put(view.getPaddingLeft()).put(view.getPaddingTop())
                .put(view.getPaddingRight()).put(view.getPaddingBottom()));
        if (view instanceof TextView && ((TextView) view).getText() != null) {
            String text = ((TextView) view).getText().toString();
            if (!text.isEmpty()) {
                node.put("text", text);
            }
        }
        if (depth < MAX_DEPTH && view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            JSONArray children = new JSONArray();
            int count = Math.min(group.getChildCount(), MAX_CHILDREN);
            for (int i = 0; i < count; i++) {
                children.put(describeView(group.getChildAt(i), depth + 1));
            }
            if (children.length() > 0) {
                node.put("children", children);
            }
        }
        return node;
    }
}
