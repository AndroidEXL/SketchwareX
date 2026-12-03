package pro.sketchware.utility;

import android.util.Pair;

import com.besome.sketch.beans.BlockBean;
import com.besome.sketch.beans.ComponentBean;
import com.besome.sketch.beans.EventBean;
import com.besome.sketch.beans.ProjectFileBean;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import a.a.a.eC;
import a.a.a.jC;
import mod.hey.studios.moreblock.ReturnMoreblockManager;

/**
 * Registers Java files imported through the Logic screen as real Sketchware
 * structures instead of dumping every method into MoreBlocks:
 * <ul>
 *   <li>Activity lifecycle methods (onCreate, onStart, ...) become real
 *       Activity events ({@link EventBean}); their blocks land under the same
 *       <code>targetId_eventName</code> key the app itself uses.</li>
 *   <li>Android APIs used by the source (Intent, SharedPreferences, MediaPlayer,
 *       ...) auto-create matching Sketchware {@link ComponentBean}s.</li>
 *   <li>Every other method becomes a MoreBlock, exactly like before.</li>
 * </ul>
 * If an event already has blocks, the imported body is imported as a MoreBlock
 * instead, so existing logic is never overwritten silently.
 */
public final class ImportCodeHelper {

    /** Component ids base -> Sketchware component type (ComponentBean.type). */
    private static final String[][] COMPONENT_MARKERS = {
            {"intent", String.valueOf(ComponentBean.COMPONENT_TYPE_INTENT),
                    "new Intent(", "startActivity(", "startActivityForResult(", "Intent("},
            {"shared_pref", String.valueOf(ComponentBean.COMPONENT_TYPE_SHAREDPREF),
                    "getSharedPreferences(", "SharedPreferences"},
            {"calendar", String.valueOf(ComponentBean.COMPONENT_TYPE_CALENDAR),
                    "Calendar.getInstance", "java.util.Calendar"},
            {"vibrator", String.valueOf(ComponentBean.COMPONENT_TYPE_VIBRATOR),
                    "Vibrator", "VibrationEffect"},
            {"timertask", String.valueOf(ComponentBean.COMPONENT_TYPE_TIMERTASK),
                    "TimerTask", "new Timer("},
            {"dialog", String.valueOf(ComponentBean.COMPONENT_TYPE_DIALOG),
                    "AlertDialog", "ProgressDialog"},
            {"mediaplayer", String.valueOf(ComponentBean.COMPONENT_TYPE_MEDIAPLAYER),
                    "MediaPlayer"},
            {"sound_pool", String.valueOf(ComponentBean.COMPONENT_TYPE_SOUNDPOOL),
                    "SoundPool"},
            {"object_animator", String.valueOf(ComponentBean.COMPONENT_TYPE_OBJECTANIMATOR),
                    "ObjectAnimator", "ValueAnimator"},
            {"gyroscope", String.valueOf(ComponentBean.COMPONENT_TYPE_GYROSCOPE),
                    "SensorManager", "TYPE_ACCELEROMETER", "TYPE_GYROSCOPE"},
            {"firebase_db", String.valueOf(ComponentBean.COMPONENT_TYPE_FIREBASE),
                    "FirebaseDatabase", "getReference("},
    };

    private ImportCodeHelper() {
    }

    /**
     * Converts {@code source} into events, components and MoreBlocks and
     * registers them — together with their variables and lists — in the given
     * project. Duplicate MoreBlock names are suffixed automatically (_2, _3, ...).
     *
     * @return the number of imported items (events + methods)
     */
    public static int importIntoProject(String scId, ProjectFileBean project, String source) {
        return importIntoProject(scId, project, source, false);
    }

    /**
     * Same as {@link #importIntoProject(String, ProjectFileBean, String)}, with
     * a {@code replaceExisting} mode: when true, the activity's current code
     * (its events and MoreBlocks) is wiped first, so the imported source fully
     * replaces it instead of being merged next to it.
     */
    public static int importIntoProject(String scId, ProjectFileBean project,
                                        String source, boolean replaceExisting) {
        JavaToBlocksConverter.Result result = JavaToBlocksConverter.convert(source);
        if (result.moreBlocks.isEmpty()) {
            return 0;
        }
        String javaName = project.getJavaName();
        eC projectData = jC.a(scId);

        if (replaceExisting) {
            wipeActivityCode(projectData, javaName);
        }

        registerVariables(projectData, javaName, result.variables);
        registerLists(projectData, javaName, result.lists);

        // Methods consumed as activity events must not double-import as MoreBlocks.
        Set<String> consumedAsEvents = new HashSet<>();
        int imported = 0;

        // 1) Activity lifecycle methods become real activity events.
        for (Map.Entry<String, ArrayList<BlockBean>> entry
                : new ArrayList<>(result.moreBlocks.entrySet())) {
            String methodName = entry.getKey();
            String[] mapped = mapToActivityEvent(methodName);
            if (mapped == null) {
                continue;
            }
            String targetId = mapped[0];
            String eventName = mapped[1];
            String eventKey = targetId + "_" + eventName;

            if (!replaceExisting
                    && hasEventWithBlocks(projectData, javaName, targetId, eventName, eventKey)) {
                // Never overwrite existing logic: fall back to a MoreBlock.
                continue;
            }

            EventBean bean = new EventBean(
                    EventBean.EVENT_TYPE_ACTIVITY, 0, targetId, eventName);
            replaceOrAddEvent(projectData, javaName, bean);
            projectData.a(javaName, eventKey, entry.getValue());
            consumedAsEvents.add(methodName);
            result.moreBlocks.remove(methodName);
            imported++;
        }

        // 2) Components referenced by the code are created if missing.
        createComponents(projectData, javaName, source);

        // 3) Remaining helper methods become MoreBlocks (unchanged behavior).
        List<Pair<String, String>> existingMoreBlocks = projectData.i(javaName);
        HashSet<String> takenNames = new HashSet<>();
        for (Pair<String, String> moreBlock : existingMoreBlocks) {
            takenNames.add(ReturnMoreblockManager.getMbName(moreBlock.first));
        }
        for (Map.Entry<String, ArrayList<BlockBean>> entry : result.moreBlocks.entrySet()) {
            String name = JavaToBlocksConverter.uniqueName(entry.getKey(), takenNames);
            if (name == null) {
                continue;
            }
            // same registration order MoreblockImporter.createEvent() uses
            projectData.a(javaName, name, name);
            projectData.a(javaName, name + "_moreBlock", entry.getValue());
            takenNames.add(name);
            imported++;
        }

        // persist everything the same way AddEventActivity does after adding events
        try {
            projectData.k();
        } catch (Exception ignored) {
        }
        return imported;
    }

    /**
     * Maps a Java method name to (targetId, eventName) of the Sketchware
     * activity event it belongs to. The onCreate body maps to the implicit
     * "initializeLogic" event (targetId "onCreate"), matching how the app
     * itself stores blocks written into onCreate. Returns null when the method
     * is not an activity event.
     */
    private static String[] mapToActivityEvent(String methodName) {
        if (methodName == null) return null;
        switch (methodName) {
            case "onCreate":
            case "initializeLogic":
                return new String[]{"onCreate", "initializeLogic"};
            case "onStart":
            case "onResume":
            case "onPause":
            case "onStop":
            case "onDestroy":
            case "onBackPressed":
            case "onActivityResult":
            case "onPostCreate":
            case "onSaveInstanceState":
            case "onRestoreInstanceState":
            case "onCreateOptionsMenu":
            case "onOptionsItemSelected":
            case "onCreateContextMenu":
            case "onContextItemSelected":
            case "onTabLayoutNewTabAdded":
                return new String[]{methodName, methodName};
            default:
                return null;
        }
    }

    /** Does the event exist AND already hold converted blocks? */
    private static boolean hasEventWithBlocks(eC projectData, String javaName,
                                              String targetId, String eventName, String eventKey) {
        for (EventBean existing : projectData.g(javaName)) {
            if (existing.eventType == EventBean.EVENT_TYPE_ACTIVITY
                    && targetId.equals(existing.targetId)
                    && eventName.equals(existing.eventName)) {
                ArrayList<BlockBean> current = projectData.a(javaName, eventKey);
                return current != null && !current.isEmpty();
            }
        }
        return false;
    }

    /**
     * Removes every event and MoreBlock of {@code javaName} — the "code" of the
     * activity — using the same two-step removal EventBean.deleteEvent() uses
     * (drop the block list, then drop the event itself). Components, variables
     * and lists are deliberately kept: they may be referenced by other pages.
     */
    private static void wipeActivityCode(eC projectData, String javaName) {
        for (EventBean event : new ArrayList<>(projectData.g(javaName))) {
            projectData.k(javaName, event.targetId + "_" + event.eventName);
            projectData.d(javaName, event.targetId, event.eventName);
        }
        ArrayList<Pair<String, String>> moreBlocks = projectData.i(javaName);
        for (Pair<String, String> moreBlock : new ArrayList<>(moreBlocks)) {
            projectData.k(javaName, moreBlock.first + "_moreBlock");
            moreBlocks.remove(moreBlock);
        }
    }

    private static void replaceOrAddEvent(eC projectData, String javaName, EventBean bean) {
        // an existing (empty) bean is kept so we do not duplicate list entries
        for (EventBean existing : projectData.g(javaName)) {
            if (existing.eventType == bean.eventType
                    && bean.targetId.equals(existing.targetId)
                    && bean.eventName.equals(existing.eventName)) {
                return;
            }
        }
        projectData.a(javaName, bean);
    }

    /** Creates the Sketchware components the imported code depends on (if missing). */
    private static void createComponents(eC projectData, String javaName, String source) {
        HashSet<String> takenIds = new HashSet<>();
        for (ComponentBean component : projectData.e(javaName)) {
            takenIds.add(component.componentId);
        }
        for (String[] spec : COMPONENT_MARKERS) {
            boolean used = false;
            for (int i = 2; i < spec.length && !used; i++) {
                used = source.contains(spec[i]);
            }
            if (!used) {
                continue;
            }
            int type = Integer.parseInt(spec[0].isEmpty() ? "0" : spec[1]);
            String id = freeComponentId(takenIds, spec[0]);
            try {
                projectData.a(javaName, type, id);
                takenIds.add(id);
            } catch (Exception ignored) {
            }
        }
    }

    /** intent1, intent2, ... following Sketchware's own component naming. */
    private static String freeComponentId(HashSet<String> takenIds, String base) {
        int n = 1;
        while (takenIds.contains(base + n)) {
            n++;
        }
        return base + n;
    }

    private static void registerVariables(eC projectData, String javaName,
                                          Map<String, Integer> variables) {
        HashSet<String> existing = new HashSet<>();
        for (Pair<Integer, String> variable : projectData.k(javaName)) {
            existing.add(variable.second);
        }
        for (Map.Entry<String, Integer> entry : variables.entrySet()) {
            if (existing.contains(entry.getKey())) {
                continue;
            }
            projectData.c(javaName, entry.getValue(), entry.getKey());
            existing.add(entry.getKey());
        }
    }

    private static void registerLists(eC projectData, String javaName,
                                      Map<String, Integer> lists) {
        HashSet<String> existing = new HashSet<>();
        for (Pair<Integer, String> list : projectData.j(javaName)) {
            existing.add(list.second);
        }
        for (Map.Entry<String, Integer> entry : lists.entrySet()) {
            if (existing.contains(entry.getKey())) {
                continue;
            }
            projectData.b(javaName, entry.getValue(), entry.getKey());
            existing.add(entry.getKey());
        }
    }
}
