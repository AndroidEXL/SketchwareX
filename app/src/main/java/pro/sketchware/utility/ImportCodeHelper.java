package pro.sketchware.utility;

import android.util.Pair;

import com.besome.sketch.beans.BlockBean;
import com.besome.sketch.beans.ProjectFileBean;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import a.a.a.eC;
import a.a.a.jC;
import mod.hey.studios.moreblock.ReturnMoreblockManager;

/**
 * Registers Java files imported through the Logic screen as real Sketchware
 * MoreBlocks. Each method of the source file becomes one MoreBlock whose body
 * holds the converted blocks (see {@link JavaToBlocksConverter}).
 * <p>
 * Registration follows the same recipe the app itself uses when a MoreBlock is
 * created ({@code eC.a(javaName, name, spec)} + {@code eC.a(javaName, name +
 * "_moreBlock", blocks)}), so the imported blocks behave exactly like
 * hand-made ones: they show up in the Logic list, open in the block editor and
 * are saved with the project. Variables and lists referenced by the converted
 * blocks are registered the same way {@code MoreblockImporter} does
 * ({@code eC.c} / {@code eC.b}), so every block's selectors resolve.
 */
public final class ImportCodeHelper {

    private ImportCodeHelper() {
    }

    /**
     * Converts {@code source} into MoreBlocks (one per method) and registers
     * them — together with their variables and lists — in the given project.
     * Duplicate MoreBlock names are suffixed automatically (_2, _3, ...).
     *
     * @return the number of imported methods
     */
    public static int importIntoProject(String scId, ProjectFileBean project, String source) {
        JavaToBlocksConverter.Result result = JavaToBlocksConverter.convert(source);
        if (result.moreBlocks.isEmpty()) {
            return 0;
        }
        String javaName = project.getJavaName();
        eC projectData = jC.a(scId);

        registerVariables(projectData, javaName, result.variables);
        registerLists(projectData, javaName, result.lists);

        List<Pair<String, String>> existingMoreBlocks = projectData.i(javaName);
        HashSet<String> takenNames = new HashSet<>();
        for (Pair<String, String> moreBlock : existingMoreBlocks) {
            takenNames.add(ReturnMoreblockManager.getMbName(moreBlock.first));
        }
        int imported = 0;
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
        return imported;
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
