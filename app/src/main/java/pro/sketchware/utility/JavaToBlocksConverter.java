package pro.sketchware.utility;

import com.besome.sketch.beans.BlockBean;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Converts plain Java method bodies into real Sketchware {@link BlockBean} chains.
 * <p>
 * Every method of the source file becomes one Sketchware MoreBlock whose body
 * holds the converted blocks. Supported statements map onto the built-in
 * Sketchware palette blocks:
 * <ul>
 *   <li>Control: {@code if}/{@code ifElse}, {@code repeat} (counting for loops),
 *   {@code forever} ({@code while(true)}), {@code stop} ({@code break})</li>
 *   <li>Variables: {@code set [int/string/boolean] to}, {@code increase}/{@code decrease},
 *   including compound assignments ({@code += -= *= /= %= ++ --})</li>
 *   <li>Maps: {@code create new map}, {@code put key}, {@code remove key}, {@code clear}</li>
 *   <li>Lists: {@code add}, {@code insert}, {@code delete at}, {@code clear}</li>
 *   <li>Components: {@code Toast}</li>
 *   <li>Calls to other converted methods become real MoreBlock call blocks</li>
 *   <li>Expressions become nested operator blocks (arithmetic, Math functions,
 *   string operations) referenced by {@code @id}, exactly like blocks built in
 *   the Sketchware editor</li>
 * </ul>
 * Anything that has no block equivalent is preserved verbatim in an
 * {@code add source directly} block, so the generated MoreBlock always behaves
 * like the original Java.
 * <p>
 * Specs and colors match what Sketchware itself saves: spec placeholders are
 * assembled the same way {@code xB.buildBlockSpec} does (from lq parameter
 * tables + block_strings.xml) and colors follow the kq palette groups.
 */
public final class JavaToBlocksConverter {

    // kq.java palette groups (harmonized with theme at runtime)
    private static final int COLOR_VAR = (int) Long.parseLong("ffee7d16", 16);
    private static final int COLOR_LIST = (int) Long.parseLong("ffcc5b22", 16);
    private static final int COLOR_CONTROL = (int) Long.parseLong("ffe1a92a", 16);
    private static final int COLOR_OP = (int) Long.parseLong("ff5cb722", 16);
    private static final int COLOR_MATH = (int) Long.parseLong("ff23b9a9", 16);
    private static final int COLOR_COMPONENT = (int) Long.parseLong("ff2ca5e2", 16);
    private static final int COLOR_MOREBLOCK = (int) Long.parseLong("ff8a55d7", 16);

    /** variable kinds */
    private static final int KIND_BOOL = 0;
    private static final int KIND_NUM = 1;
    private static final int KIND_STR = 2;
    private static final int KIND_MAP = 3;
    private static final int KIND_LIST_NUM = 11;
    private static final int KIND_LIST_STR = 12;
    private static final int KIND_LIST_MAP = 13;

    private static final List<String> NON_METHOD_WORDS = Arrays.asList(
            "if", "else", "for", "while", "do", "switch", "case", "default",
            "try", "catch", "finally", "return", "new", "synchronized");

    /** MoreBlock name -> flat block list of its body, insertion ordered. */
    public static class Result {
        public final Map<String, ArrayList<BlockBean>> moreBlocks = new LinkedHashMap<>();
        /** sketchware variable name -> type (0 bool, 1 number, 2 String, 3 Map) */
        public final Map<String, Integer> variables = new LinkedHashMap<>();
        /** sketchware list name -> type (1 List Number, 2 List String, 3 List Map) */
        public final Map<String, Integer> lists = new LinkedHashMap<>();
        public int convertedMethods;
        public int skippedMethods;
    }

    private JavaToBlocksConverter() {
    }

    public static Result convert(String javaSource) {
        Result result = new Result();
        String stripped = stripComments(javaSource == null ? "" : javaSource);
        List<MethodDef> methods = findMethods(stripped);
        // pass 1: reserve unique moreblock names so calls between methods resolve
        Map<String, String> uniqueNames = new LinkedHashMap<>();
        for (MethodDef method : methods) {
            String unique = uniqueName(method.name, uniqueNames.keySet());
            if (unique != null) {
                uniqueNames.put(method.name, unique);
            }
        }
        // pass 2: convert bodies
        for (MethodDef method : methods) {
            String name = uniqueNames.get(method.name);
            if (name == null) {
                result.skippedMethods++;
                continue;
            }
            MethodContext ctx = new MethodContext(name, result, uniqueNames.values());
            try {
                List<BlockBean> roots = new ArrayList<>();
                parseStatements(stripped, method.bodyStart, method.bodyEnd, ctx, roots);
                linkChain(roots);
                result.moreBlocks.put(name, reachableBlocks(roots, ctx.all));
                result.convertedMethods++;
            } catch (Exception e) {
                result.skippedMethods++;
            }
        }
        return result;
    }

    /** Sanitizes into a valid MoreBlock name, suffixing _2/_3... when taken. */
    public static String uniqueName(String raw, java.util.Set<String> taken) {
        String name = raw == null ? "" : raw.replaceAll("[^A-Za-z0-9_]", "_");
        if (name.isEmpty() || Character.isDigit(name.charAt(0))) {
            name = "_" + name;
        }
        if (!taken.contains(name)) {
            return name;
        }
        for (int i = 2; i < 1000; i++) {
            if (!taken.contains(name + "_" + i)) {
                return name + "_" + i;
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- context

    private static final class MethodContext {
        final String method;
        final Result result;
        final java.util.Collection<String> knownMethods;
        final List<BlockBean> all = new ArrayList<>();
        int lastId;
        /** java local/param name -> sketchware name (prefixed) */
        final Map<String, String> locals = new LinkedHashMap<>();
        /** java local/param name -> kind */
        final Map<String, Integer> kinds = new LinkedHashMap<>();

        MethodContext(String method, Result result, java.util.Collection<String> knownMethods) {
            this.method = method;
            this.result = result;
            this.knownMethods = knownMethods;
        }

        int nextId() {
            return ++lastId;
        }

        BlockBean register(BlockBean bean) {
            all.add(bean);
            return bean;
        }
    }

    /** Unsupported expression marker: falls back to raw text or add-source-directly. */
    private static final class UnsupportedException extends RuntimeException {
    }

    private static void unsupported() {
        throw new UnsupportedException();
    }

    // ---------------------------------------------------------------- bean factories

    private static BlockBean statementBean(MethodContext ctx, String spec, String opCode, int color) {
        BlockBean bean = new BlockBean(String.valueOf(ctx.nextId()), spec, " ", "", opCode);
        bean.color = color;
        return ctx.register(bean);
    }

    private static BlockBean getVarBean(MethodContext ctx, String swName, int kind) {
        String type;
        String typeName = "";
        int color;
        switch (kind) {
            case KIND_BOOL -> type = "b";
            case KIND_STR -> type = "s";
            case KIND_MAP -> type = "a";
            case KIND_LIST_NUM -> {
                type = "l";
                typeName = "List Number";
            }
            case KIND_LIST_STR -> {
                type = "l";
                typeName = "List String";
            }
            case KIND_LIST_MAP -> {
                type = "l";
                typeName = "List Map";
            }
            default -> type = "d";
        }
        color = kind >= KIND_LIST_NUM ? COLOR_LIST : COLOR_VAR;
        BlockBean bean = new BlockBean(String.valueOf(ctx.nextId()), swName, type, typeName, "getVar");
        bean.color = color;
        return ctx.register(bean);
    }

    /** Produces a reference parameter ("@id") to a getVar block for the local. */
    private static String varRef(MethodContext ctx, String javaName) {
        String swName = ctx.locals.get(javaName);
        if (swName == null) {
            unsupported();
        }
        int kind = ctx.kinds.containsKey(javaName) ? ctx.kinds.get(javaName) : KIND_NUM;
        BlockBean bean = getVarBean(ctx, swName, kind);
        return "@" + bean.id;
    }

    // ---------------------------------------------------------------- specs (xB.buildBlockSpec output)

    private static BlockBean setVarInt(MethodContext ctx, String var, String valueParam) {
        BlockBean bean = statementBean(ctx, "set %m.varInt to %d", "setVarInt", COLOR_VAR);
        bean.parameters.add(var);
        bean.parameters.add(valueParam);
        return bean;
    }

    private static BlockBean setVarString(MethodContext ctx, String var, String valueParam) {
        BlockBean bean = statementBean(ctx, "set %m.varStr to %s", "setVarString", COLOR_VAR);
        bean.parameters.add(var);
        bean.parameters.add(valueParam);
        return bean;
    }

    private static BlockBean setVarBoolean(MethodContext ctx, String var, String valueParam) {
        BlockBean bean = statementBean(ctx, "set %m.varBool to %b", "setVarBoolean", COLOR_VAR);
        bean.parameters.add(var);
        bean.parameters.add(valueParam);
        return bean;
    }

    private static BlockBean asdBlock(MethodContext ctx, String rawCode) {
        BlockBean bean = statementBean(ctx, "add source directly %s.inputOnly", "addSourceDirectly", COLOR_OP);
        bean.parameters.add(rawCode);
        return bean;
    }

    // ---------------------------------------------------------------- statement parsing

    private static final class Statement {
        BlockBean root;
        int end;
    }

    private static void parseStatements(String src, int start, int end,
                                        MethodContext ctx, List<BlockBean> roots) {
        int pos = skipWhitespace(src, start, end);
        while (pos < end) {
            Statement st = parseOneStatement(src, pos, end, ctx);
            if (st == null) {
                break;
            }
            if (st.root != null) {
                roots.add(st.root);
            }
            if (st.end <= pos) {
                break; // safety: no progress
            }
            pos = skipWhitespace(src, st.end, end);
        }
    }

    private static Statement parseOneStatement(String src, int pos, int end, MethodContext ctx) {
        Statement result = new Statement();
        String word = readWord(src, pos);

        switch (word) {
            case "if" -> {
                return parseIf(src, pos, end, ctx, result);
            }
            case "for" -> {
                return parseFor(src, pos, end, ctx, result);
            }
            case "while" -> {
                return parseWhile(src, pos, end, ctx, result);
            }
            case "do" -> {
                return parseDoWhile(src, pos, end, ctx, result);
            }
            case "break" -> {
                result.root = statementBean(ctx, "stop", "break", COLOR_CONTROL);
                result.end = Math.min(findStatementEnd(src, pos, end) + 1, end);
                return result;
            }
            case "continue", "return", "try", "catch", "finally", "switch",
                 "synchronized", "throw", "assert" -> {
                return wholeConstructAsd(src, pos, end, ctx, result);
            }
            case "final" -> {
                int after = skipWhitespace(src, pos + 5, end);
                return parseOneStatement(src, after, end, ctx);
            }
            default -> {
            }
        }

        // declaration? (primitive/String/Map/List type keywords)
        String declared = declarationType(word);
        if (declared != null) {
            return parseDeclaration(src, pos, end, ctx, result);
        }
        if (word.isEmpty()) {
            // '{...}' block or stray char: skip into it
            if (pos < end && src.charAt(pos) == '{') {
                int close = matchBrace(src, pos, end);
                result.end = close < 0 ? end : close + 1;
            } else {
                result.end = pos + 1;
            }
            return result;
        }

        return parseExpressionStatement(src, pos, end, ctx, result);
    }

    private static String declarationType(String word) {
        switch (word) {
            case "int", "long", "short", "byte", "float", "double",
                 "Integer", "Double", "Float", "Long",
                 "String", "boolean", "Boolean",
                 "Map", "HashMap", "LinkedHashMap",
                 "ArrayList", "List" -> {
                return word;
            }
            default -> {
                return null;
            }
        }
    }

    private static Statement parseDeclaration(String src, int pos, int end,
                                              MethodContext ctx, Statement result) {
        String type = readWord(src, pos);
        int cursor = skipWhitespace(src, pos + type.length(), end);
        String generics = "";
        if ("<".equals(charAt(src, cursor))) {
            int gt = matchAngle(src, cursor, end);
            if (gt < 0) {
                return wholeConstructAsd(src, pos, end, ctx, result);
            }
            generics = src.substring(cursor + 1, gt);
            cursor = skipWhitespace(src, gt + 1, end);
        }
        int stmtEnd = findStatementEnd(src, cursor, end);
        String declaratorText = src.substring(cursor, Math.min(stmtEnd + 1, end)).trim();
        if (declaratorText.endsWith(";")) {
            declaratorText = declaratorText.substring(0, declaratorText.length() - 1);
        }
        String[] declarators = splitTopLevel(declaratorText, ',');
        String prefix = type + (generics.isEmpty() ? "" : "<" + generics + ">") + " ";
        List<BlockBean> beans = new ArrayList<>();
        for (String declarator : declarators) {
            declarator = declarator.trim();
            if (declarator.isEmpty()) {
                continue;
            }
            int eq = topLevelIndexOf(declarator, "=");
            String dName;
            String init;
            if (eq > 0 && !isComparisonAssign(declarator, eq)) {
                dName = declarator.substring(0, eq).trim();
                init = declarator.substring(eq + 1).trim();
            } else {
                dName = declarator;
                init = "";
            }
            if (dName.isEmpty() || !dName.matches("\\w+")) {
                // array declarators or unusual shapes: keep raw
                beans.add(asdBlock(ctx, prefix + declarator + ";"));
                continue;
            }
            registerDeclaration(ctx, type, dName, generics);
            BlockBean bean = declarationBeanFor(ctx, dName, init, prefix + declarator + ";");
            if (bean != null) {
                beans.add(bean);
            }
        }
        linkChain(beans);
        result.root = beans.isEmpty() ? null : beans.get(0);
        result.end = Math.min(stmtEnd + 1, end);
        return result;
    }

    /** Emits the initialization block for one registered declarator, if any. */
    private static BlockBean declarationBeanFor(MethodContext ctx, String name,
                                                String init, String rawWithSemicolon) {
        int kind = ctx.kinds.get(name);
        if (init.isEmpty()) {
            return null; // declaration without initializer: nothing to emit
        }
        if (kind == KIND_MAP) {
            if (init.contains("new HashMap") || init.contains("new LinkedHashMap")) {
                BlockBean bean = statementBean(ctx, "%m.varMap create new map", "mapCreateNew", COLOR_VAR);
                bean.parameters.add(ctx.locals.get(name));
                return bean;
            }
            return null;
        }
        if (kind >= KIND_LIST_NUM) {
            return null; // lists are pre-declared fields in Sketchware
        }
        try {
            switch (kind) {
                case KIND_BOOL -> {
                    return setVarBoolean(ctx, ctx.locals.get(name), init);
                }
                case KIND_NUM -> {
                    return setVarInt(ctx, ctx.locals.get(name), compileNumberOrRaw(ctx, init));
                }
                case KIND_STR -> {
                    return setVarString(ctx, ctx.locals.get(name), compileString(ctx, init));
                }
                default -> {
                    return null;
                }
            }
        } catch (UnsupportedException e) {
            return asdBlock(ctx, rawWithSemicolon);
        }
    }

    private static void registerDeclaration(MethodContext ctx, String type, String name, String generics) {
        int kind;
        switch (type) {
            case "String" -> kind = KIND_STR;
            case "boolean", "Boolean" -> kind = KIND_BOOL;
            case "Map", "HashMap", "LinkedHashMap" -> kind = KIND_MAP;
            case "ArrayList", "List" -> {
                kind = inferListKind(generics, "");
            }
            default -> kind = KIND_NUM;
        }
        String swName = ctx.method + "_" + name;
        ctx.locals.put(name, swName);
        ctx.kinds.put(name, kind);
        if (kind == KIND_MAP) {
            ctx.result.variables.put(swName, KIND_MAP);
        } else if (kind >= KIND_LIST_NUM) {
            ctx.result.lists.put(swName, kind - KIND_LIST_NUM + 1);
        } else {
            ctx.result.variables.put(swName, kind);
        }
    }

    private static int inferListKind(String generics, String rhs) {
        if (generics.contains("String")) {
            return KIND_LIST_STR;
        }
        if (generics.contains("HashMap") || generics.contains("Map")) {
            return KIND_LIST_MAP;
        }
        if (generics.contains("Double") || generics.contains("Integer")
                || generics.contains("Float") || generics.contains("Long")
                || generics.contains("Number")) {
            return KIND_LIST_NUM;
        }
        // diamond operator: peek at the first add() argument literal
        String source = generics.isEmpty() ? (rhs == null ? "" : rhs) : generics;
        if (source.isEmpty()) {
            return KIND_LIST_STR;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\\.add\\s*\\(\\s*(\"?)").matcher(source);
        if (m.find()) {
            return m.group(1).isEmpty() ? KIND_LIST_NUM : KIND_LIST_STR;
        }
        return KIND_LIST_STR;
    }

    private static Statement parseExpressionStatement(String src, int pos, int end,
                                                      MethodContext ctx, Statement result) {
        int stmtEnd = findStatementEnd(src, pos, end);
        String raw = src.substring(pos, Math.min(stmtEnd + 1, end)).trim();
        result.end = Math.min(stmtEnd + 1, end);
        // statement body without the trailing semicolon
        String body = raw.endsWith(";") ? raw.substring(0, raw.length() - 1).trim() : raw;

        // increment / decrement
        if (body.endsWith("++") || body.endsWith("--")) {
            String target = body.substring(0, body.length() - 2).trim();
            if (ctx.locals.containsKey(target) && ctx.kinds.get(target) == KIND_NUM) {
                String spec = "%m.varInt increase 1";
                String opCode = "increaseInt";
                if (body.endsWith("--")) {
                    spec = "%m.varInt decrease 1";
                    opCode = "decreaseInt";
                }
                BlockBean bean = statementBean(ctx, spec, opCode, COLOR_VAR);
                bean.parameters.add(ctx.locals.get(target));
                result.root = bean;
                return result;
            }
            result.root = asdBlock(ctx, raw);
            return result;
        }

        // compound assignment
        String[] compounds = {"+=", "-=", "*=", "/=", "%="};
        for (String compound : compounds) {
            int idx = topLevelIndexOf(body, compound);
            if (idx > 0) {
                String target = body.substring(0, idx).trim();
                String rhs = body.substring(idx + compound.length()).trim();
                result.root = compoundAssign(ctx, target, compound.charAt(0), rhs, src, pos + idx + compound.length(), raw);
                return result;
            }
        }

        // plain assignment
        int assign = topLevelIndexOf(body, "=");
        if (assign > 0 && !isComparisonAssign(body, assign)) {
            String target = body.substring(0, assign).trim();
            String rhs = body.substring(assign + 1).trim();
            result.root = tryAssignment(ctx, target, rhs, src, pos, stmtEnd, raw);
            return result;
        }

        // method calls
        result.root = tryMethodCall(ctx, body, src, pos, stmtEnd);
        return result;
    }

    private static boolean isComparisonAssign(String raw, int assignIdx) {
        if (assignIdx > 0) {
            char prev = raw.charAt(assignIdx - 1);
            if (prev == '=' || prev == '!' || prev == '<' || prev == '>') {
                return true; // ==, !=, >=, <=
            }
        }
        return assignIdx + 1 < raw.length() && raw.charAt(assignIdx + 1) == '=';
    }

    private static BlockBean tryAssignment(MethodContext ctx, String target, String rhs,
                                           String src, int stmtStart, int stmtEnd, String raw) {
        if (!ctx.locals.containsKey(target)) {
            return asdBlock(ctx, raw);
        }
        int kind = ctx.kinds.get(target);
        try {
            switch (kind) {
                case KIND_NUM -> {
                    return setVarInt(ctx, ctx.locals.get(target),
                            compileNumberOrRaw(ctx, rhs, src, stmtStart, stmtEnd));
                }
                case KIND_BOOL -> {
                    return setVarBoolean(ctx, ctx.locals.get(target), rhs);
                }
                case KIND_STR -> {
                    String param = compileString(ctx, rhs, src, stmtStart, stmtEnd);
                    return setVarString(ctx, ctx.locals.get(target), param);
                }
                default -> {
                    return asdBlock(ctx, raw);
                }
            }
        } catch (UnsupportedException e) {
            return asdBlock(ctx, raw);
        }
    }

    private static BlockBean compoundAssign(MethodContext ctx, String target, char op,
                                            String rhs, String src, int rhsStart, String raw) {
        if (!ctx.locals.containsKey(target) || ctx.kinds.get(target) != KIND_NUM) {
            return asdBlock(ctx, raw);
        }
        String swName = ctx.locals.get(target);
        try {
            String rhsParam = compileNumber(ctx, rhs, src, rhsStart, rhsStart + rhs.length());
            BlockBean bean = statementBean(ctx, "set %m.varInt to %d", "setVarInt", COLOR_VAR);
            bean.parameters.add(swName);
            // x op= rhs  =>  set x to (x op rhs)
            BlockBean opBean = statementBean(ctx, arithSpec(String.valueOf(op)),
                    String.valueOf(op), COLOR_OP);
            opBean.parameters.add(varRef(ctx, target));
            opBean.parameters.add(rhsParam);
            bean.parameters.add("@" + opBean.id);
            return bean;
        } catch (UnsupportedException e) {
            // raw arithmetic always compiles
            BlockBean bean = statementBean(ctx, "set %m.varInt to %d", "setVarInt", COLOR_VAR);
            bean.parameters.add(swName);
            bean.parameters.add("(" + swName + ") " + op + " (" + rhs + ")");
            return bean;
        }
    }

    private static Statement parseFor(String src, int pos, int end,
                                      MethodContext ctx, Statement result) {
        int parenOpen = skipWhitespace(src, pos + 3, end);
        int parenClose = matchParen(src, parenOpen, end);
        if (parenClose < 0) {
            return wholeConstructAsd(src, pos, end, ctx, result);
        }
        String header = src.substring(parenOpen + 1, parenClose).trim();
        String[] parts = splitTopLevel(header, ';');
        int bodyOpen = skipWhitespace(src, parenClose + 1, end);
        int bodyClose = matchBrace(src, bodyOpen, end);
        if (bodyClose < 0) {
            bodyClose = end;
            bodyOpen--;
        }

        // only "int i = X; i < N; i++" style converts to repeat
        if (parts.length == 3) {
            java.util.regex.Matcher init = java.util.regex.Pattern
                    .compile("^(int|long|short|byte|double|float)\\s+(\\w+)\\s*=\\s*(.+)$")
                    .matcher(parts[0].trim());
            java.util.regex.Matcher cond = java.util.regex.Pattern
                    .compile("^(\\w+)\\s*(<=?)\\s*(.+)$").matcher(parts[1].trim());
            String update = parts[2].trim();
            if (init.matches() && cond.matches()) {
                String var = init.group(2);
                if (cond.group(1).equals(var)) {
                    boolean inclusive = cond.group(2).equals("<=");
                    boolean countingUp = update.equals(var + "++")
                            || update.equals(var + " += 1") || update.equals(var + "+=1")
                            || update.equals(var + " = " + var + " + 1");
                    if (countingUp) {
                        String bodySrc = src.substring(bodyOpen + 1, bodyClose);
                        if (!bodyReferencesIdent(bodySrc, var)) {
                            // Sketchware repeat owns the counter internally;
                            // the loop variable is scoped to the loop in Java too
                            String count = cond.group(3).trim();
                            if (inclusive) {
                                count = "(" + count + ") + 1";
                            }
                            BlockBean repeat = statementBean(ctx, "repeat %d", "repeat", COLOR_CONTROL);
                            repeat.parameters.add(count);
                            int bodyStart = bodyOpen + 1;
                            ArrayList<BlockBean> bodyRoots = new ArrayList<>();
                            parseStatements(src, Math.min(bodyStart, end), bodyClose, ctx, bodyRoots);
                            linkChain(bodyRoots);
                            repeat.subStack1 = bodyRoots.isEmpty() ? -1
                                    : Integer.parseInt(bodyRoots.get(0).id);
                            result.root = repeat;
                            result.end = Math.min(bodyClose + 1, end);
                            return result;
                        }
                    }
                }
            }
        }
        return wholeConstructAsd(src, pos, end, ctx, result);
    }

    private static boolean bodyReferencesIdent(String body, String ident) {
        // identifiers outside of string/char literals
        int i = 0;
        while (i < body.length()) {
            char c = body.charAt(i);
            if (c == '"') {
                i = skipString(body, i, body.length());
            } else if (c == '\'') {
                i = skipChar(body, i, body.length());
            } else if (Character.isJavaIdentifierStart(c)) {
                int start = i;
                while (i < body.length() && Character.isJavaIdentifierPart(body.charAt(i))) {
                    i++;
                }
                if (body.substring(start, i).equals(ident)) {
                    return true;
                }
            } else {
                i++;
            }
        }
        return false;
    }

    private static Statement parseWhile(String src, int pos, int end,
                                        MethodContext ctx, Statement result) {
        int parenOpen = skipWhitespace(src, pos + 5, end);
        int parenClose = matchParen(src, parenOpen, end);
        if (parenClose >= 0 && src.substring(parenOpen + 1, parenClose).trim().equals("true")) {
            int bodyOpen = skipWhitespace(src, parenClose + 1, end);
            int bodyClose = matchBrace(src, bodyOpen, end);
            if (bodyClose > 0) {
                BlockBean forever = statementBean(ctx, "forever", "forever", COLOR_CONTROL);
                ArrayList<BlockBean> bodyRoots = new ArrayList<>();
                parseStatements(src, bodyOpen + 1, bodyClose, ctx, bodyRoots);
                linkChain(bodyRoots);
                forever.subStack1 = bodyRoots.isEmpty() ? -1
                        : Integer.parseInt(bodyRoots.get(0).id);
                result.root = forever;
                result.end = Math.min(bodyClose + 1, end);
                return result;
            }
        }
        return wholeConstructAsd(src, pos, end, ctx, result);
    }

    private static Statement parseDoWhile(String src, int pos, int end,
                                          MethodContext ctx, Statement result) {
        int bodyOpen = skipWhitespace(src, pos + 2, end);
        int bodyClose = matchBrace(src, bodyOpen, end);
        if (bodyClose >= 0) {
            int probe = skipWhitespace(src, bodyClose + 1, end);
            if (isWordAt(src, probe, "while")) {
                int parenOpen = skipWhitespace(src, probe + 5, end);
                int parenClose = matchParen(src, parenOpen, end);
                if (parenClose >= 0 && src.substring(parenOpen + 1, parenClose).trim().equals("true")) {
                    BlockBean forever = statementBean(ctx, "forever", "forever", COLOR_CONTROL);
                    ArrayList<BlockBean> bodyRoots = new ArrayList<>();
                    parseStatements(src, bodyOpen + 1, bodyClose, ctx, bodyRoots);
                    linkChain(bodyRoots);
                    forever.subStack1 = bodyRoots.isEmpty() ? -1
                            : Integer.parseInt(bodyRoots.get(0).id);
                    int stmtEnd = parenClose + 1;
                    while (stmtEnd < end && src.charAt(stmtEnd) != ';') {
                        stmtEnd++;
                    }
                    result.root = forever;
                    result.end = Math.min(stmtEnd + 1, end);
                    return result;
                }
            }
        }
        return wholeConstructAsd(src, pos, end, ctx, result);
    }

    private static Statement parseIf(String src, int pos, int end, MethodContext ctx,
                                     Statement result) {
        int parenOpen = skipWhitespace(src, pos + 2, end);
        int parenClose = matchParen(src, parenOpen, end);
        if (parenClose < 0) {
            return wholeConstructAsd(src, pos, end, ctx, result);
        }
        String condition = src.substring(parenOpen + 1, parenClose).trim();
        int bodyOpen = skipWhitespace(src, parenClose + 1, end);

        BlockBean ifBean = statementBean(ctx, "if %b then", "if", COLOR_CONTROL);
        ifBean.parameters.add(condition);
        result.root = ifBean;

        int bodyStart = bodyOpen + 1;
        int bodyClose = matchBrace(src, bodyOpen, end);
        if (bodyClose < 0) {
            bodyStart = bodyOpen;
            bodyClose = end;
        }
        ArrayList<BlockBean> thenRoots = new ArrayList<>();
        parseStatements(src, Math.min(bodyStart, end), bodyClose, ctx, thenRoots);
        linkChain(thenRoots);
        ifBean.subStack1 = thenRoots.isEmpty() ? -1
                : Integer.parseInt(thenRoots.get(0).id);

        int after = skipWhitespace(src, Math.min(bodyClose + 1, end), end);
        if (isWordAt(src, after, "else")) {
            ifBean.opCode = "ifElse";
            int afterElse = skipWhitespace(src, after + 4, end);
            if (isWordAt(src, afterElse, "if")) {
                Statement nested = parseOneStatement(src, afterElse, end, ctx);
                if (nested != null && nested.root != null) {
                    ifBean.subStack2 = Integer.parseInt(nested.root.id);
                    result.end = nested.end;
                } else {
                    result.end = afterElse;
                }
                return result;
            }
            if (afterElse < end && src.charAt(afterElse) == '{') {
                int elseClose = matchBrace(src, afterElse, end);
                if (elseClose < 0) {
                    elseClose = end;
                }
                ArrayList<BlockBean> elseRoots = new ArrayList<>();
                parseStatements(src, afterElse + 1, elseClose, ctx, elseRoots);
                linkChain(elseRoots);
                ifBean.subStack2 = elseRoots.isEmpty() ? -1
                        : Integer.parseInt(elseRoots.get(0).id);
                result.end = Math.min(elseClose + 1, end);
                return result;
            }
            Statement single = parseOneStatement(src, afterElse, end, ctx);
            if (single != null && single.root != null) {
                ifBean.subStack2 = Integer.parseInt(single.root.id);
                result.end = single.end;
            } else {
                result.end = afterElse;
            }
            return result;
        }
        result.end = Math.min(bodyClose + 1, end);
        return result;
    }

    private static Statement wholeConstructAsd(String src, int pos, int end,
                                               MethodContext ctx, Statement result) {
        String word = readWord(src, pos);
        int open = skipWhitespace(src, pos + word.length(), end);
        if (open < end && src.charAt(open) == '(') {
            int parenClose = matchParen(src, open, end);
            if (parenClose >= 0) {
                open = skipWhitespace(src, parenClose + 1, end);
            }
        }
        if (open < end && src.charAt(open) == '{') {
            int close = matchBrace(src, open, end);
            if (close >= 0) {
                int stop = Math.min(close + 1, end);
                if ("do".equals(word)) {
                    int probe = skipWhitespace(src, stop, end);
                    if (isWordAt(src, probe, "while")) {
                        int whileParen = skipWhitespace(src, probe + 5, end);
                        int parenClose = matchParen(src, whileParen, end);
                        if (parenClose >= 0) {
                            probe = parenClose + 1;
                            while (probe < end && src.charAt(probe) != ';') {
                                probe++;
                            }
                            stop = Math.min(probe + 1, end);
                        }
                    }
                }
                result.root = asdBlock(ctx, src.substring(pos, stop).trim());
                result.end = stop;
                return result;
            }
        }
        int stmtEnd = findStatementEnd(src, pos, end);
        result.root = asdBlock(ctx, src.substring(pos, Math.min(stmtEnd + 1, end)).trim());
        result.end = Math.min(stmtEnd + 1, end);
        return result;
    }

    // ---------------------------------------------------------------- method call statements

    private static BlockBean tryMethodCall(MethodContext ctx, String raw,
                                           String src, int stmtStart, int stmtEnd) {
        // Toast.makeText(ctx, MSG, LENGTH).show();
        java.util.regex.Matcher toast = java.util.regex.Pattern
                .compile("^Toast\\s*\\.\\s*makeText\\s*\\(([\\s\\S]*)\\)\\s*\\.\\s*show\\(\\s*\\)$")
                .matcher(raw);
        if (toast.matches()) {
            String[] args = splitTopLevel(toast.group(1), ',');
            if (args.length == 3) {
                try {
                    BlockBean bean = statementBean(ctx, "Toast %s", "doToast", COLOR_COMPONENT);
                    bean.parameters.add(compileString(ctx, args[1].trim(),
                            src, stmtStart, stmtEnd));
                    return bean;
                } catch (UnsupportedException e) {
                    return asdBlock(ctx, raw);
                }
            }
            return asdBlock(ctx, raw);
        }

        // map.put(k, v) / map.remove(k) / map.clear()
        java.util.regex.Matcher call = java.util.regex.Pattern
                .compile("^(\\w+)\\s*\\.\\s*(\\w+)\\s*\\(([\\s\\S]*)\\)$").matcher(raw);
        if (call.matches()) {
            String target = call.group(1);
            String method = call.group(2);
            String argText = call.group(3).trim();
            String[] args = argText.isEmpty() ? new String[0] : splitTopLevel(argText, ',');
            Integer kind = ctx.kinds.get(target);
            String swName = ctx.locals.get(target);
            if (kind != null && swName != null) {
                try {
                    if (kind == KIND_MAP) {
                        switch (method) {
                            case "put" -> {
                                if (args.length == 2) {
                                    BlockBean bean = statementBean(ctx,
                                            "%m.varMap put key %s value %s", "mapPut", COLOR_VAR);
                                    bean.parameters.add(swName);
                                    bean.parameters.add(compileString(ctx, args[0].trim(), src, stmtStart, stmtEnd));
                                    bean.parameters.add(compileString(ctx, args[1].trim(), src, stmtStart, stmtEnd));
                                    return bean;
                                }
                            }
                            case "remove" -> {
                                if (args.length == 1) {
                                    BlockBean bean = statementBean(ctx,
                                            "%m.varMap remove key %s", "mapRemoveKey", COLOR_VAR);
                                    bean.parameters.add(swName);
                                    bean.parameters.add(compileString(ctx, args[0].trim(), src, stmtStart, stmtEnd));
                                    return bean;
                                }
                            }
                            case "clear" -> {
                                if (args.length == 0) {
                                    BlockBean bean = statementBean(ctx, "%m.varMap clear", "mapClear", COLOR_VAR);
                                    bean.parameters.add(swName);
                                    return bean;
                                }
                            }
                            default -> {
                            }
                        }
                    } else if (kind >= KIND_LIST_NUM) {
                        boolean numberList = kind == KIND_LIST_NUM;
                        switch (method) {
                            case "add" -> {
                                if (args.length == 1) {
                                    if (numberList) {
                                        BlockBean bean = statementBean(ctx, "add %d to %m.listInt",
                                                "addListInt", COLOR_LIST);
                                        bean.parameters.add(compileNumber(ctx, args[0].trim(), src, stmtStart, stmtEnd));
                                        bean.parameters.add(swName);
                                        return bean;
                                    }
                                    BlockBean bean = statementBean(ctx, "add %s to %m.listStr",
                                            "addListStr", COLOR_LIST);
                                    bean.parameters.add(compileString(ctx, args[0].trim(), src, stmtStart, stmtEnd));
                                    bean.parameters.add(swName);
                                    return bean;
                                }
                                if (args.length == 2) {
                                    String value = numberList
                                            ? compileNumber(ctx, args[1].trim(), src, stmtStart, stmtEnd)
                                            : compileString(ctx, args[1].trim(), src, stmtStart, stmtEnd);
                                    String idx = compileNumber(ctx, args[0].trim(), src, stmtStart, stmtEnd);
                                    BlockBean bean = statementBean(ctx,
                                            numberList ? "insert %d at %d to %m.listInt" : "insert %s at %d to %m.listStr",
                                            numberList ? "insertListInt" : "insertListStr", COLOR_LIST);
                                    bean.parameters.add(value);
                                    bean.parameters.add(idx);
                                    bean.parameters.add(swName);
                                    return bean;
                                }
                            }
                            case "remove" -> {
                                if (args.length == 1) {
                                    // only index-based remove converts (Object remove stays raw)
                                    String arg = args[0].trim();
                                    if (!arg.startsWith("\"") && !arg.startsWith("'")) {
                                        BlockBean bean = statementBean(ctx, "delete at %d of %m.list",
                                                "deleteList", COLOR_LIST);
                                        bean.parameters.add(compileNumber(ctx, arg, src, stmtStart, stmtEnd));
                                        bean.parameters.add(swName);
                                        return bean;
                                    }
                                }
                            }
                            case "clear" -> {
                                if (args.length == 0) {
                                    BlockBean bean = statementBean(ctx, "clear %m.list", "clearList", COLOR_LIST);
                                    bean.parameters.add(swName);
                                    return bean;
                                }
                            }
                            default -> {
                            }
                        }
                    }
                } catch (UnsupportedException e) {
                    return asdBlock(ctx, raw);
                }
            }
        }

        // call to another converted method (zero-arg) -> definedFunc block
        java.util.regex.Matcher plain = java.util.regex.Pattern
                .compile("^(\\w+)\\s*\\(\\s*\\)$").matcher(raw);
        if (plain.matches() && ctx.knownMethods.contains(plain.group(1))) {
            BlockBean bean = statementBean(ctx, plain.group(1), "definedFunc", COLOR_MOREBLOCK);
            return bean;
        }

        return asdBlock(ctx, raw);
    }

    // ---------------------------------------------------------------- expression compiler

    /**
     * Compiles a numeric expression into an operator-block reference ("@id")
     * or a raw numeric literal. Throws UnsupportedException when no block
     * representation exists; callers then fall back to raw text.
     */
    private static String compileNumberOrRaw(MethodContext ctx, String expr) {
        try {
            return compileNumber(ctx, expr);
        } catch (UnsupportedException e) {
            return expr;
        }
    }

    private static String compileNumberOrRaw(MethodContext ctx, String expr,
                                             String src, int start, int end) {
        return compileNumberOrRaw(ctx, expr);
    }

    private static String compileNumber(MethodContext ctx, String expr,
                                        String src, int start, int end) {
        return compileNumber(ctx, expr);
    }

    private static String compileNumber(MethodContext ctx, String expr) {
        Node node = parseExpression(expr);
        return emitNumber(ctx, node);
    }

    private static String emitNumber(MethodContext ctx, Node node) {
        switch (node.kind) {
            case NUM_LITERAL -> {
                return node.text;
            }
            case IDENT -> {
                Integer kind = ctx.kinds.get(node.text);
                if (kind != null && kind == KIND_NUM) {
                    return varRef(ctx, node.text);
                }
                unsupported();
            }
            case BINARY -> {
                String op = mapBinaryOp(node.op);
                if (op == null) {
                    unsupported();
                }
                BlockBean bean = statementBean(ctx, arithSpec(op), op, COLOR_OP);
                bean.parameters.add(emitNumber(ctx, node.left));
                bean.parameters.add(emitNumber(ctx, node.right));
                return "@" + bean.id;
            }
            case UNARY -> {
                if (node.op.equals("-")) {
                    if (node.left.kind == NodeKind.NUM_LITERAL) {
                        return "-" + node.left.text;
                    }
                    String inner = emitNumber(ctx, node.left);
                    if (inner.startsWith("@")) {
                        // negated block expression: (0 - x) minus block
                        BlockBean bean = statementBean(ctx, "%d - %d", "-", COLOR_OP);
                        bean.parameters.add("0");
                        bean.parameters.add(inner);
                        return "@" + bean.id;
                    }
                    return "-" + inner;
                }
                unsupported();
            }
            case CALL, FIELD_ACCESS -> {
                return emitNumberCall(ctx, node);
            }
            default -> unsupported();
        }
        unsupported();
        return null;
    }

    private static String emitNumberCall(MethodContext ctx, Node node) {
        // Math.xxx(...)
        if (node.target != null && node.target.kind == NodeKind.IDENT
                && node.target.text.equals("Math")) {
            String fn = node.method;
            String spec = "";
            String opCode = "";
            switch (fn) {
                case "abs" -> {
                    spec = "absolute value of %d";
                    opCode = "mathAbs";
                }
                case "sqrt" -> {
                    spec = "square root of %d";
                    opCode = "mathSqrt";
                }
                case "pow" -> {
                    spec = "%d to the %d power";
                    opCode = "mathPow";
                }
                case "min" -> {
                    spec = "minimum of %d and %d";
                    opCode = "mathMin";
                }
                case "max" -> {
                    spec = "maximum of %d and %d";
                    opCode = "mathMax";
                }
                case "round" -> {
                    spec = "round %d";
                    opCode = "mathRound";
                }
                case "ceil" -> {
                    spec = "ceil %d";
                    opCode = "mathCeil";
                }
                case "floor" -> {
                    spec = "floor %d";
                    opCode = "mathFloor";
                }
                case "sin" -> {
                    spec = "sin %d";
                    opCode = "mathSin";
                }
                case "cos" -> {
                    spec = "cos %d";
                    opCode = "mathCos";
                }
                case "tan" -> {
                    spec = "tan %d";
                    opCode = "mathTan";
                }
                case "log" -> {
                    spec = "ln %d";
                    opCode = "mathLog";
                }
                case "log10" -> {
                    spec = "log %d";
                    opCode = "mathLog10";
                }
                case "exp" -> {
                    spec = "exp %d";
                    opCode = "mathExp";
                }
                case "toRadians" -> {
                    spec = "Degree %d to Radian";
                    opCode = "mathToRadian";
                }
                case "toDegrees" -> {
                    spec = "Radian %d to Degree";
                    opCode = "mathToDegree";
                }
                case "PI" -> {
                    spec = "PI(\u03c0)";
                    opCode = "mathPi";
                }
                case "E" -> {
                    spec = "E(e)";
                    opCode = "mathE";
                }
                default -> unsupported();
            }
            BlockBean bean = statementBean(ctx, spec, opCode, COLOR_MATH);
            if (node.args.isEmpty() && (fn.equals("PI") || fn.equals("E"))) {
                return "@" + bean.id;
            }
            if (node.args.size() == 1) {
                bean.parameters.add(emitNumber(ctx, node.args.get(0)));
            } else if (node.args.size() == 2) {
                bean.parameters.add(emitNumber(ctx, node.args.get(0)));
                bean.parameters.add(emitNumber(ctx, node.args.get(1)));
            } else {
                unsupported();
            }
            return "@" + bean.id;
        }
        // <listVar>.size()
        if (node.target != null && node.target.kind == NodeKind.IDENT && node.method.equals("size")) {
            Integer kind = ctx.kinds.get(node.target.text);
            if (kind != null && (kind == KIND_LIST_NUM || kind == KIND_LIST_STR || kind == KIND_LIST_MAP)) {
                BlockBean bean = statementBean(ctx, "length of %m.list", "lengthList", COLOR_LIST);
                bean.parameters.add(ctx.locals.get(node.target.text));
                return "@" + bean.id;
            }
            if (kind != null && kind == KIND_MAP) {
                BlockBean bean = statementBean(ctx, "%m.varMap size", "mapSize", COLOR_VAR);
                bean.parameters.add(ctx.locals.get(node.target.text));
                return "@" + bean.id;
            }
        }
        // <strVar>.length()
        if (node.target != null && node.target.kind == NodeKind.IDENT && node.method.equals("length")
                && node.args.isEmpty()) {
            Integer kind = ctx.kinds.get(node.target.text);
            if (kind != null && kind == KIND_STR) {
                BlockBean bean = statementBean(ctx, "length of %s", "stringLength", COLOR_OP);
                bean.parameters.add(varRef(ctx, node.target.text));
                return "@" + bean.id;
            }
        }
        // SketchwareUtil.getRandom(a, b)
        if (node.target != null && node.target.kind == NodeKind.IDENT
                && node.target.text.equals("SketchwareUtil") && node.method.equals("getRandom")
                && node.args.size() == 2) {
            BlockBean bean = statementBean(ctx, "pick random %d to %d", "random", COLOR_OP);
            bean.parameters.add(emitNumber(ctx, node.args.get(0)));
            bean.parameters.add(emitNumber(ctx, node.args.get(1)));
            return "@" + bean.id;
        }
        unsupported();
        return null;
    }

    private static String arithSpec(String op) {
        return switch (op) {
            case "+" -> "%d + %d";
            case "-" -> "%d - %d";
            case "*" -> "%d * %d";
            case "/" -> "%d / %d";
            case "%" -> "%d % %d";
            case ">" -> "%d > %d";
            case "<" -> "%d < %d";
            case "=" -> "%d = %d";
            case "&&" -> "%b and %b";
            case "||" -> "%b or %b";
            default -> "";
        };
    }

    private static String mapBinaryOp(String javaOp) {
        return switch (javaOp) {
            case "+", "-", "*", "/", "%", ">", "<" -> javaOp;
            case "==" -> "=";
            case "&&", "||" -> javaOp;
            default -> null;
        };
    }

    /**
     * Compiles a string expression into a raw literal, a "@id" getVar/string
     * block reference, or a nested stringJoin tree. Throws UnsupportedException
     * when no faithful block representation exists.
     */
    private static String compileString(MethodContext ctx, String expr,
                                        String src, int start, int end) {
        return compileString(ctx, expr);
    }

    private static String compileString(MethodContext ctx, String expr) {
        Node node = parseExpression(expr);
        return emitString(ctx, node);
    }

    private static String emitString(MethodContext ctx, Node node) {
        switch (node.kind) {
            case STR_LITERAL -> {
                return node.text; // decoded content; Fx re-quotes/escapes it
            }
            case NUM_LITERAL -> {
                // Java string-concat of a number: Sketchware toString block
                BlockBean bean = statementBean(ctx, "toString %d without decimal", "toString", COLOR_OP);
                bean.parameters.add(node.text);
                return "@" + bean.id;
            }
            case CHAR_LITERAL -> {
                return node.text; // behaves like a one-char string
            }
            case IDENT -> {
                Integer kind = ctx.kinds.get(node.text);
                if (kind != null && kind == KIND_STR) {
                    return varRef(ctx, node.text);
                }
                if (kind != null && kind == KIND_NUM) {
                    // number variable inside a string expression: Sketchware toString block
                    BlockBean bean = statementBean(ctx, "toString %d without decimal", "toString", COLOR_OP);
                    bean.parameters.add(emitNumber(ctx, node));
                    return "@" + bean.id;
                }
                unsupported();
            }
            case BINARY -> {
                if (node.op.equals("+") && (isStringy(ctx, node.left) || isStringy(ctx, node.right))) {
                    BlockBean join = statementBean(ctx, "join %s and %s", "stringJoin", COLOR_OP);
                    join.parameters.add(emitString(ctx, node.left));
                    join.parameters.add(emitString(ctx, node.right));
                    return "@" + join.id;
                }
                unsupported();
            }
            case CALL -> {
                return emitStringCall(ctx, node);
            }
            default -> unsupported();
        }
        unsupported();
        return null;
    }

    private static boolean isStringy(MethodContext ctx, Node node) {
        switch (node.kind) {
            case STR_LITERAL:
                return true;
            case IDENT: {
                Integer kind = ctx.kinds.get(node.text);
                return kind != null && kind == KIND_STR;
            }
            case CALL: {
                String m = node.method;
                return m.equals("toString") || m.equals("trim") || m.equals("toUpperCase")
                        || m.equals("toLowerCase") || m.equals("substring") || m.equals("concat")
                        || m.equals("replace") || m.equals("replaceAll") || m.equals("replaceFirst")
                        || m.equals("valueOf") || m.equals("get");
            }
            case BINARY:
                return node.op.equals("+")
                        && (isStringy(ctx, node.left) || isStringy(ctx, node.right));
            default:
                return false;
        }
    }

    private static String emitStringCall(MethodContext ctx, Node node) {
        String m = node.method;
        switch (m) {
            case "trim" -> {
                if (node.args.isEmpty() && node.target != null) {
                    BlockBean bean = statementBean(ctx, "trim %s", "trim", COLOR_OP);
                    bean.parameters.add(stringTargetParam(ctx, node.target));
                    return "@" + bean.id;
                }
            }
            case "toUpperCase" -> {
                if (node.args.isEmpty() && node.target != null) {
                    BlockBean bean = statementBean(ctx, "toUpperCase %s", "toUpperCase", COLOR_OP);
                    bean.parameters.add(stringTargetParam(ctx, node.target));
                    return "@" + bean.id;
                }
            }
            case "toLowerCase" -> {
                if (node.args.isEmpty() && node.target != null) {
                    BlockBean bean = statementBean(ctx, "toLowerCase %s", "toLowerCase", COLOR_OP);
                    bean.parameters.add(stringTargetParam(ctx, node.target));
                    return "@" + bean.id;
                }
            }
            case "concat" -> {
                if (node.args.size() == 1 && node.target != null) {
                    BlockBean bean = statementBean(ctx, "join %s and %s", "stringJoin", COLOR_OP);
                    bean.parameters.add(stringTargetParam(ctx, node.target));
                    bean.parameters.add(emitString(ctx, node.args.get(0)));
                    return "@" + bean.id;
                }
            }
            case "substring" -> {
                if (node.args.size() == 2 && node.target != null) {
                    BlockBean bean = statementBean(ctx, "%s substring %d to %d", "stringSub", COLOR_OP);
                    bean.parameters.add(stringTargetParam(ctx, node.target));
                    bean.parameters.add(emitNumber(ctx, node.args.get(0)));
                    bean.parameters.add(emitNumber(ctx, node.args.get(1)));
                    return "@" + bean.id;
                }
            }
            case "replace" -> {
                if (node.args.size() == 2 && node.target != null) {
                    BlockBean bean = statementBean(ctx, "%s replace all %s with %s", "stringReplace", COLOR_OP);
                    bean.parameters.add(stringTargetParam(ctx, node.target));
                    bean.parameters.add(emitString(ctx, node.args.get(0)));
                    bean.parameters.add(emitString(ctx, node.args.get(1)));
                    return "@" + bean.id;
                }
            }
            case "replaceAll" -> {
                if (node.args.size() == 2 && node.target != null) {
                    BlockBean bean = statementBean(ctx, "%s replace all RegEx %s with %s", "stringReplaceAll", COLOR_OP);
                    bean.parameters.add(stringTargetParam(ctx, node.target));
                    bean.parameters.add(emitString(ctx, node.args.get(0)));
                    bean.parameters.add(emitString(ctx, node.args.get(1)));
                    return "@" + bean.id;
                }
            }
            case "replaceFirst" -> {
                if (node.args.size() == 2 && node.target != null) {
                    BlockBean bean = statementBean(ctx, "%s replace first RegEx %s with %s", "stringReplaceFirst", COLOR_OP);
                    bean.parameters.add(stringTargetParam(ctx, node.target));
                    bean.parameters.add(emitString(ctx, node.args.get(0)));
                    bean.parameters.add(emitString(ctx, node.args.get(1)));
                    return "@" + bean.id;
                }
            }
            case "valueOf" -> {
                // String.valueOf(x): static call, target == String type usage
                if (node.args.size() == 1) {
                    Node arg = node.args.get(0);
                    Integer kind = arg.kind == NodeKind.IDENT ? ctx.kinds.get(arg.text) : null;
                    if (kind != null && kind == KIND_STR) {
                        return emitString(ctx, arg);
                    }
                    if (kind != null && kind == KIND_NUM) {
                        BlockBean bean = statementBean(ctx, "toString %d without decimal", "toString", COLOR_OP);
                        bean.parameters.add(emitNumber(ctx, arg));
                        return "@" + bean.id;
                    }
                    if (arg.kind == NodeKind.NUM_LITERAL) {
                        BlockBean bean = statementBean(ctx, "toString %d without decimal", "toString", COLOR_OP);
                        bean.parameters.add(arg.text);
                        return "@" + bean.id;
                    }
                    if (arg.kind == NodeKind.STR_LITERAL) {
                        return arg.text;
                    }
                }
            }
            case "get" -> {
                if (node.args.size() == 1 && node.target != null
                        && node.target.kind == NodeKind.IDENT) {
                    Integer kind = ctx.kinds.get(node.target.text);
                    if (kind != null && kind == KIND_MAP) {
                        // <mapVar>.get(key) -> mapGet (generates .get(key).toString())
                        BlockBean bean = statementBean(ctx, "%m.varMap get key %s", "mapGet", COLOR_VAR);
                        bean.parameters.add(ctx.locals.get(node.target.text));
                        bean.parameters.add(emitString(ctx, node.args.get(0)));
                        return "@" + bean.id;
                    }
                    if (kind != null && kind == KIND_LIST_STR) {
                        // <listVar>.get(index) -> getAtListStr (generates .get((int)(index)))
                        BlockBean bean = statementBean(ctx, "get at %d of %m.listStr", "getAtListStr", COLOR_LIST);
                        bean.parameters.add(compileNumber(ctx, exprOf(node.args.get(0))));
                        bean.parameters.add(ctx.locals.get(node.target.text));
                        return "@" + bean.id;
                    }
                }
            }
            case "toString" -> {
                if (node.args.isEmpty() && node.target != null
                        && node.target.kind == NodeKind.IDENT) {
                    Integer kind = ctx.kinds.get(node.target.text);
                    if (kind != null && kind == KIND_NUM) {
                        BlockBean bean = statementBean(ctx, "toString %d without decimal", "toString", COLOR_OP);
                        bean.parameters.add(emitNumber(ctx, node.target));
                        return "@" + bean.id;
                    }
                    if (kind != null && kind == KIND_STR) {
                        return varRef(ctx, node.target.text);
                    }
                }
            }
            default -> {
            }
        }
        unsupported();
        return null;
    }

    private static String stringTargetParam(MethodContext ctx, Node target) {
        if (target.kind == NodeKind.IDENT) {
            Integer kind = ctx.kinds.get(target.text);
            if (kind != null && kind == KIND_STR) {
                return varRef(ctx, target.text);
            }
        }
        return emitString(ctx, target);
    }

    // ---------------------------------------------------------------- mini expression parser

    private enum NodeKind {
        NUM_LITERAL, STR_LITERAL, CHAR_LITERAL, BOOL_LITERAL, NULL_LITERAL,
        IDENT, BINARY, UNARY, CALL, FIELD_ACCESS, OTHER
    }

    private static final class Node {
        NodeKind kind;
        String text;   // literal content / identifier name
        String raw;    // original source slice
        int rawStart;  // span in the parsed expression text
        int rawEnd;
        String op;
        Node left;
        Node right;
        Node target;   // receiver of a method call
        String method;
        ArrayList<Node> args = new ArrayList<>();
    }

    private static String exprOf(Node node) {
        return node.raw == null ? node.text : node.raw;
    }

    private static final class Token {
        final String type; // id, num, str, char, op, punct
        final String value;
        final int start;
        final int end;
        final String decoded; // for str/char literals: decoded content

        Token(String type, String value, int start, int end, String decoded) {
            this.type = type;
            this.value = value;
            this.start = start;
            this.end = end;
            this.decoded = decoded;
        }
    }

    private static List<Token> tokenize(String expr) {
        List<Token> tokens = new ArrayList<>();
        int i = 0;
        int n = expr.length();
        while (i < n) {
            char c = expr.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
            } else if (c == '"') {
                int close = skipString(expr, i, n);
                String raw = expr.substring(i, Math.min(close + 1, n));
                tokens.add(new Token("str", raw, i, close + 1, decodeEscapes(raw.substring(1, Math.max(raw.length() - 1, 1)))));
                i = close + 1;
            } else if (c == '\'') {
                int close = skipChar(expr, i, n);
                String raw = expr.substring(i, Math.min(close + 1, n));
                tokens.add(new Token("char", raw, i, close + 1, decodeEscapes(raw.substring(1, Math.max(raw.length() - 1, 1)))));
                i = close + 1;
            } else if (Character.isJavaIdentifierStart(c)) {
                int s = i;
                while (i < n && Character.isJavaIdentifierPart(expr.charAt(i))) {
                    i++;
                }
                tokens.add(new Token("id", expr.substring(s, i), s, i, null));
            } else if (Character.isDigit(c) || (c == '.' && i + 1 < n && Character.isDigit(expr.charAt(i + 1)))) {
                int s = i;
                while (i < n && (Character.isDigit(expr.charAt(i)) || expr.charAt(i) == '.'
                        || expr.charAt(i) == 'L' || expr.charAt(i) == 'l'
                        || expr.charAt(i) == 'f' || expr.charAt(i) == 'F'
                        || expr.charAt(i) == 'd' || expr.charAt(i) == 'D')) {
                    // stop at identifier chars that are not number suffixes (e.g. "1.toString" won't occur)
                    if ((expr.charAt(i) == 'd' || expr.charAt(i) == 'D' || expr.charAt(i) == 'f' || expr.charAt(i) == 'F'
                            || expr.charAt(i) == 'L' || expr.charAt(i) == 'l')
                            && i + 1 < n && (Character.isJavaIdentifierPart(expr.charAt(i + 1)))) {
                        break;
                    }
                    i++;
                }
                tokens.add(new Token("num", expr.substring(s, i), s, i, null));
            } else {
                int s = i;
                String two = i + 1 < n ? expr.substring(i, i + 2) : "";
                if (two.equals("&&") || two.equals("||") || two.equals("==") || two.equals("!=")
                        || two.equals(">=") || two.equals("<=") || two.equals("++") || two.equals("--")) {
                    i += 2;
                } else {
                    i++;
                }
                tokens.add(new Token("op", expr.substring(s, i), s, i, null));
            }
        }
        return tokens;
    }

    private static String decodeEscapes(String s) {
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(i + 1);
                switch (n) {
                    case 'n' -> out.append('\n');
                    case 't' -> out.append('\t');
                    case 'r' -> out.append('\r');
                    case 'b' -> out.append('\b');
                    case 'f' -> out.append('\f');
                    case '"' -> out.append('"');
                    case '\'' -> out.append('\'');
                    case '\\' -> out.append('\\');
                    default -> {
                        out.append(c).append(n);
                    }
                }
                i++;
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    private static final class Parser {
        final List<Token> tokens;
        int pos;
        final String source;

        Parser(String source) {
            this.source = source;
            this.tokens = tokenize(source);
        }

        Node parse() {
            Node node = parseExpression();
            return node;
        }

        Token peek() {
            return pos < tokens.size() ? tokens.get(pos) : null;
        }

        Token next() {
            return tokens.get(pos++);
        }

        boolean matchOp(String op) {
            Token t = peek();
            if (t != null && t.type.equals("op") && t.value.equals(op)) {
                pos++;
                return true;
            }
            return false;
        }

        Node parseExpression() {
            Node left = parsePrimary();
            while (true) {
                Token t = peek();
                if (t == null || !t.type.equals("op")) {
                    return left;
                }
                String v = t.value;
                boolean binary = v.equals("+") || v.equals("-") || v.equals("*") || v.equals("/")
                        || v.equals("%") || v.equals("&&") || v.equals("||")
                        || v.equals("==") || v.equals("!=") || v.equals(">")
                        || v.equals("<") || v.equals(">=") || v.equals("<=");
                if (!binary) {
                    return left;
                }
                pos++;
                Node right = parsePrimary();
                Node bin = new Node();
                bin.kind = NodeKind.BINARY;
                bin.op = v;
                bin.left = left;
                bin.right = right;
                bin.raw = source.substring(left.rawStart, right.rawEnd);
                bin.rawStart = left.rawStart;
                bin.rawEnd = right.rawEnd;
                left = bin;
            }
        }

        Node parsePrimary() {
            Token t = peek();
            if (t == null) {
                unsupported();
            }
            if (t.type.equals("op") && t.value.equals("(")) {
                pos++;
                Node inner = parseExpression();
                if (!matchOp(")")) {
                    unsupported();
                }
                return inner;
            }
            if (t.type.equals("op") && (t.value.equals("-") || t.value.equals("!"))) {
                pos++;
                Node operand = parsePrimary();
                Node un = new Node();
                un.kind = NodeKind.UNARY;
                un.op = t.value;
                un.left = operand;
                un.raw = source.substring(t.start, operand.rawEnd);
                un.rawStart = t.start;
                un.rawEnd = operand.rawEnd;
                return un;
            }
            if (t.type.equals("num")) {
                pos++;
                Node node = new Node();
                node.kind = NodeKind.NUM_LITERAL;
                node.text = t.value;
                node.raw = t.value;
                node.rawStart = t.start;
                node.rawEnd = t.end;
                return node;
            }
            if (t.type.equals("str")) {
                pos++;
                Node node = new Node();
                node.kind = NodeKind.STR_LITERAL;
                node.text = t.decoded;
                node.raw = t.value;
                node.rawStart = t.start;
                node.rawEnd = t.end;
                return node;
            }
            if (t.type.equals("char")) {
                pos++;
                Node node = new Node();
                node.kind = NodeKind.CHAR_LITERAL;
                node.text = t.decoded;
                node.raw = t.value;
                node.rawStart = t.start;
                node.rawEnd = t.end;
                return node;
            }
            if (t.type.equals("id")) {
                String word = t.value;
                if (word.equals("true") || word.equals("false")) {
                    pos++;
                    Node node = new Node();
                    node.kind = NodeKind.BOOL_LITERAL;
                    node.text = word;
                    node.raw = word;
                    node.rawStart = t.start;
                    node.rawEnd = t.end;
                    return node;
                }
                if (word.equals("null")) {
                    pos++;
                    Node node = new Node();
                    node.kind = NodeKind.NULL_LITERAL;
                    node.text = "null";
                    node.raw = "null";
                    node.rawStart = t.start;
                    node.rawEnd = t.end;
                    return node;
                }
                if (word.equals("new")) {
                    unsupported(); // constructor calls have no block form
                }
                pos++;
                Node node = new Node();
                node.kind = NodeKind.IDENT;
                node.text = word;
                node.raw = word;
                node.rawStart = t.start;
                node.rawEnd = t.end;
                // method chain: ident(.ident(...))* and field access
                while (true) {
                    Token dot = peek();
                    if (dot == null || !dot.type.equals("op") || !dot.value.equals(".")) {
                        break;
                    }
                    Token name = pos + 1 < tokens.size() ? tokens.get(pos + 1) : null;
                    if (name == null) {
                        break;
                    }
                    if (name.type.equals("id")) {
                        Token open = pos + 2 < tokens.size() ? tokens.get(pos + 2) : null;
                        if (open != null && open.type.equals("op") && open.value.equals("(")) {
                            pos += 3; // consume '.', name, '('
                            Node call = new Node();
                            call.kind = NodeKind.CALL;
                            call.target = node;
                            call.method = name.value;
                            call.raw = name.value;
                            call.rawStart = node.rawStart;
                            if (!matchOp(")")) {
                                // parse args
                                while (true) {
                                    call.args.add(parseExpression());
                                    if (matchOp(",")) {
                                        continue;
                                    }
                                    if (matchOp(")")) {
                                        break;
                                    }
                                    unsupported();
                                }
                            }
                            call.rawEnd = tokens.get(pos - 1).end;
                            call.raw = source.substring(call.rawStart, call.rawEnd);
                            node = call;
                            continue;
                        }
                        // plain field access
                        pos += 2;
                        Node field = new Node();
                        field.kind = NodeKind.FIELD_ACCESS;
                        field.target = node;
                        field.method = name.value;
                        field.raw = source.substring(node.rawStart, name.end);
                        field.rawStart = node.rawStart;
                        field.rawEnd = name.end;
                        node = field;
                        continue;
                    }
                    break;
                }
                return node;
            }
            unsupported();
            return null;
        }
    }

    private static Node parseExpression(String expr) {
        return new Parser(expr).parse();
    }

    // ---------------------------------------------------------------- helpers

    private static String charAt(String src, int pos) {
        return pos < src.length() ? String.valueOf(src.charAt(pos)) : "";
    }

    private static int matchAngle(String src, int open, int end) {
        int depth = 0;
        for (int i = open; i < end; i++) {
            char c = src.charAt(i);
            if (c == '<') {
                depth++;
            } else if (c == '>') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    /** Splits at top-level (outside parens/brackets/strings) occurrences of the separator. */
    private static String[] splitTopLevel(String text, char sep) {
        List<String> parts = new ArrayList<>();
        int depth = 0;
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '"') {
                i = skipString(text, i, text.length());
            } else if (c == '\'') {
                i = skipChar(text, i, text.length());
            } else if (c == '(' || c == '[') {
                depth++;
            } else if (c == ')' || c == ']') {
                depth--;
            } else if (c == sep && depth == 0) {
                parts.add(text.substring(start, i));
                start = i + 1;
            }
        }
        parts.add(text.substring(start));
        return parts.toArray(new String[0]);
    }

    private static int topLevelIndexOf(String text, String needle) {
        int depth = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '"') {
                i = skipString(text, i, text.length());
            } else if (c == '\'') {
                i = skipChar(text, i, text.length());
            } else if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
            } else if (depth == 0 && text.startsWith(needle, i)) {
                return i;
            }
        }
        return -1;
    }

    private static void linkChain(List<BlockBean> roots) {
        for (int i = 0; i < roots.size() - 1; i++) {
            roots.get(i).nextBlock = Integer.parseInt(roots.get(i + 1).id);
        }
    }

    /**
     * Keeps only beans reachable from the root chain via nextBlock,
     * subStack1/subStack2 and "@id" parameter references; drops orphans left
     * behind by failed conversions.
     */
    private static ArrayList<BlockBean> reachableBlocks(List<BlockBean> roots, List<BlockBean> all) {
        Map<String, BlockBean> byId = new LinkedHashMap<>();
        for (BlockBean bean : all) {
            byId.put(bean.id, bean);
        }
        HashSet<String> visited = new HashSet<>();
        ArrayList<BlockBean> stack = new ArrayList<>(roots);
        while (!stack.isEmpty()) {
            BlockBean bean = stack.remove(stack.size() - 1);
            if (bean == null || visited.contains(bean.id)) {
                continue;
            }
            visited.add(bean.id);
            if (bean.nextBlock >= 0) {
                stack.add(byId.get(String.valueOf(bean.nextBlock)));
            }
            if (bean.subStack1 >= 0) {
                stack.add(byId.get(String.valueOf(bean.subStack1)));
            }
            if (bean.subStack2 >= 0) {
                stack.add(byId.get(String.valueOf(bean.subStack2)));
            }
            for (String param : bean.parameters) {
                if (param != null && param.startsWith("@")) {
                    stack.add(byId.get(param.substring(1)));
                }
            }
        }
        ArrayList<BlockBean> out = new ArrayList<>();
        for (BlockBean bean : all) {
            if (visited.contains(bean.id)) {
                out.add(bean);
            }
        }
        return out;
    }

    private static int skipWhitespace(String src, int pos, int end) {
        while (pos < end && Character.isWhitespace(src.charAt(pos))) {
            pos++;
        }
        return pos;
    }

    private static String readWord(String src, int pos) {
        int i = pos;
        while (i < src.length() && Character.isJavaIdentifierPart(src.charAt(i))) {
            i++;
        }
        return src.substring(pos, i);
    }

    private static boolean isWordAt(String src, int pos, String word) {
        if (pos < 0 || pos + word.length() > src.length()) {
            return false;
        }
        if (!src.startsWith(word, pos)) {
            return false;
        }
        if (pos > 0 && Character.isJavaIdentifierPart(src.charAt(pos - 1))) {
            return false;
        }
        int after = pos + word.length();
        return after >= src.length() || !Character.isJavaIdentifierPart(src.charAt(after));
    }

    private static int matchParen(String src, int open, int end) {
        if (open >= end || src.charAt(open) != '(') {
            return -1;
        }
        int depth = 0;
        for (int i = open; i < end; i++) {
            char c = src.charAt(i);
            if (c == '"') {
                i = skipString(src, i, end);
            } else if (c == '\'') {
                i = skipChar(src, i, end);
            } else if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static int matchBrace(String src, int open, int end) {
        if (open >= end || src.charAt(open) != '{') {
            return -1;
        }
        int depth = 0;
        for (int i = open; i < end; i++) {
            char c = src.charAt(i);
            if (c == '"') {
                i = skipString(src, i, end);
            } else if (c == '\'') {
                i = skipChar(src, i, end);
            } else if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static int findStatementEnd(String src, int pos, int end) {
        int paren = 0;
        for (int i = pos; i < end; i++) {
            char c = src.charAt(i);
            if (c == '"') {
                i = skipString(src, i, end);
            } else if (c == '\'') {
                i = skipChar(src, i, end);
            } else if (c == '(') {
                paren++;
            } else if (c == ')') {
                paren--;
            } else if (c == ';' && paren <= 0) {
                return i;
            }
        }
        return end - 1;
    }

    private static int skipString(String src, int openQuote, int end) {
        for (int i = openQuote + 1; i < end; i++) {
            if (src.charAt(i) == '\\') {
                i++;
            } else if (src.charAt(i) == '"') {
                return i;
            }
        }
        return end - 1;
    }

    private static int skipChar(String src, int openQuote, int end) {
        for (int i = openQuote + 1; i < end; i++) {
            if (src.charAt(i) == '\\') {
                i++;
            } else if (src.charAt(i) == '\'') {
                return i;
            }
        }
        return end - 1;
    }

    /** Removes line and block comments while keeping string/char literals intact. */
    private static String stripComments(String src) {
        StringBuilder out = new StringBuilder(src.length());
        int i = 0;
        int n = src.length();
        while (i < n) {
            char c = src.charAt(i);
            if (c == '"' || c == '\'') {
                char quote = c;
                out.append(c);
                i++;
                while (i < n) {
                    char s = src.charAt(i);
                    out.append(s);
                    if (s == '\\' && i + 1 < n) {
                        out.append(src.charAt(i + 1));
                        i += 2;
                        continue;
                    }
                    i++;
                    if (s == quote) {
                        break;
                    }
                }
            } else if (c == '/' && i + 1 < n && src.charAt(i + 1) == '/') {
                while (i < n && src.charAt(i) != '\n') {
                    i++;
                }
            } else if (c == '/' && i + 1 < n && src.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < n && !(src.charAt(i) == '*' && src.charAt(i + 1) == '/')) {
                    i++;
                }
                i += 2;
                out.append(' ');
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    // ---------------------------------------------------------------- method finder

    private static final class MethodDef {
        String name;
        int bodyStart;
        int bodyEnd;
    }

    /**
     * Finds class-level methods: a '{' whose previous non-space char is ')'
     * while the brace depth is 1 (directly inside the class body).
     */
    private static List<MethodDef> findMethods(String src) {
        List<MethodDef> methods = new ArrayList<>();
        int depth = 0;
        for (int i = 0; i < src.length(); i++) {
            char c = src.charAt(i);
            if (c == '"') {
                i = skipString(src, i, src.length());
            } else if (c == '\'') {
                i = skipChar(src, i, src.length());
            } else if (c == '{') {
                if (depth == 1) {
                    int p = i - 1;
                    while (p >= 0 && Character.isWhitespace(src.charAt(p))) {
                        p--;
                    }
                    if (p >= 0 && src.charAt(p) == ')') {
                        int parenOpen = matchParenBackwards(src, p);
                        if (parenOpen > 0) {
                            int nameEnd = parenOpen - 1;
                            while (nameEnd >= 0 && Character.isWhitespace(src.charAt(nameEnd))) {
                                nameEnd--;
                            }
                            int nameStart = nameEnd;
                            while (nameStart >= 0 && Character.isJavaIdentifierPart(src.charAt(nameStart))) {
                                nameStart--;
                            }
                            String name = src.substring(nameStart + 1, nameEnd + 1);
                            if (!name.isEmpty() && !NON_METHOD_WORDS.contains(name)) {
                                MethodDef def = new MethodDef();
                                def.name = name;
                                def.bodyStart = i + 1;
                                def.bodyEnd = matchBrace(src, i, src.length());
                                if (def.bodyEnd < 0) {
                                    def.bodyEnd = src.length();
                                }
                                methods.add(def);
                            }
                        }
                    }
                }
                depth++;
            } else if (c == '}') {
                depth--;
            }
        }
        return methods;
    }

    private static int matchParenBackwards(String src, int close) {
        int depth = 0;
        for (int i = close; i >= 0; i--) {
            char c = src.charAt(i);
            if (c == ')') {
                depth++;
            } else if (c == '(') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }
}
