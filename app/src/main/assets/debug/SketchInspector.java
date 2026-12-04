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
 * release builds do not install the receiver.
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
                    }

                    @Override
                    public void onActivityPaused(Activity activity) {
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
                        if (resumedActivity == activity) resumedActivity = null;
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
                    if (ACTION_PERF_REQUEST.equals(intent.getAction())) {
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
