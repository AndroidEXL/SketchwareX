package <?package_name?>;

import android.app.Activity;
import android.app.Application;
import android.content.BroadcastReceiver;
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
 * running app. Registration is skipped in non-debuggable builds, so release
 * builds stay silent.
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
    private static final int MAX_DEPTH = 40;
    private static final int MAX_CHILDREN = 300;

    private static Activity resumedActivity;
    private static volatile long frameCountSinceLastSample;
    private static volatile long lastPerfSampleAt;
    private static final long PERF_WINDOW_MS = 1000;

    public static void register(final Application application) {
        if ((application.getApplicationInfo().flags
                & ApplicationInfo.FLAG_DEBUGGABLE) == 0) {
            return; // never active in release builds
        }
        /* FPS: count choreographer frames between two perf requests. */
        android.view.Choreographer.getInstance().postFrameCallback(
                new android.view.Choreographer.FrameCallback() {
                    @Override
                    public void doFrame(long frameTimeNanos) {
                        frameCountSinceLastSample++;
                        android.view.Choreographer.getInstance()
                                .postFrameCallback(this);
                    }
                });
        application.registerActivityLifecycleCallbacks(
                new Application.ActivityLifecycleCallbacks() {
                    @Override
                    public void onActivityResumed(Activity activity) {
                        resumedActivity = activity;
                    }

                    @Override
                    public void onActivityPaused(Activity activity) {
                    }

                    @Override
                    public void onActivityCreated(Activity activity, Bundle bundle) {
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
                    }
                });

        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                try {
                    String replyPackage = intent.getStringExtra(EXTRA_REPLY_PACKAGE);
                    if (replyPackage == null || replyPackage.isEmpty()) {
                        return;
                    }
                    JSONObject result = new JSONObject();
                    result.put("pkg", context.getPackageName());
                    if (ACTION_PERF_REQUEST.equals(intent.getAction())) {
                        android.os.Debug.MemoryInfo info = new android.os.Debug.MemoryInfo();
                        android.os.Debug.getMemoryInfo(info);
                        result.put("ram_kb", info.getTotalPss());
                        long now = android.os.SystemClock.elapsedRealtime();
                        long window = lastPerfSampleAt == 0L
                                ? PERF_WINDOW_MS
                                : Math.max(1, now - lastPerfSampleAt);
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
        if (Build.VERSION.SDK_INT >= 33) {
            application.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            application.registerReceiver(receiver, filter);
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
