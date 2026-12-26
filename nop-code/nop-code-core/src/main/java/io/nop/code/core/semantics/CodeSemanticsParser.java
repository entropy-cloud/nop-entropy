package io.nop.code.core.semantics;

import io.nop.commons.util.StringHelper;
import io.nop.core.model.object.DynamicObject;
import io.nop.core.resource.component.ResourceComponentManager;

import java.util.ArrayList;
import java.util.List;

/**
 * N10.1: {@code code-semantics} DSL 解析器。
 *
 * <p>装载链（沿 nop-lint 先例）：{@code code-semantics.register-model.xml} 将
 * fileType {@code code-semantics.xml} 注册到 xdsl-loader；{@link ResourceComponentManager}
 * 完成 xdef 结构校验（{@code /nop/code/schema/code-semantics.xdef}）与 x:extends
 * Delta 合成，产出 {@link DynamicObject}；本类将其转换为强类型
 * {@link CodeSemanticsModel}。结构非法（缺 id / 缺必填子节点 / context 既无
 * fileGlob 也无 call）显式抛 {@link IllegalArgumentException}，不静默跳过。</p>
 */
public final class CodeSemanticsParser {

    /**
     * The code-semantics DSL metamodel VFS path.
     */
    public static final String CODE_SEMANTICS_XDEF_PATH = "/nop/code/schema/code-semantics.xdef";

    private CodeSemanticsParser() {
    }

    /**
     * Loads a {@code *.code-semantics.xml} resource through the registered
     * component loader (xdef validation + x:extends delta merge) and parses
     * it into a typed model in a single call.
     */
    public static CodeSemanticsModel load(String resourcePath) {
        Object model;
        try {
            model = ResourceComponentManager.instance().loadComponentModel(resourcePath);
        } catch (Exception e) {
            throw new IllegalArgumentException("Failed to load code-semantics model from resource '"
                    + resourcePath + "': " + e.getMessage(), e);
        }
        return parse(model);
    }

    /**
     * Parses the validated dynamic model produced by the XDSL pipeline into a
     * typed {@link CodeSemanticsModel}.
     */
    public static CodeSemanticsModel parse(Object model) {
        if (!(model instanceof DynamicObject dyn))
            throw new IllegalArgumentException("Unsupported code-semantics model type: "
                    + (model == null ? "null" : model.getClass().getName())
                    + " (expected the DynamicObject produced by the XDSL pipeline)");

        return new CodeSemanticsModel(
                text(dyn, "name"),
                parsePropertyMappings(dyn),
                parseStringPropPaths(dyn),
                parseClassFolds(dyn),
                parseRefactorPolicies(dyn),
                parseUsagePolicies(dyn));
    }

    private static List<PropertyMappingRule> parsePropertyMappings(DynamicObject dyn) {
        List<PropertyMappingRule> result = new ArrayList<>();
        for (Object item : list(dyn, "propertyMappings")) {
            DynamicObject node = asDyn(item, "propertyMapping");
            String id = requireId(node, "propertyMapping");
            String language = requireText(node, id, "language");
            List<PropertyMappingRule.AccessorRule> accessors = new ArrayList<>();
            for (Object acc : list(node, "accessors")) {
                DynamicObject a = asDyn(acc, "accessor");
                String pattern = requireText(a, id, "accessor.pattern");
                String kind = text(a, "kind");
                if (!StringHelper.isEmpty(kind) && !"read".equals(kind) && !"write".equals(kind))
                    throw new IllegalArgumentException("propertyMapping '" + id
                            + "' declares unsupported accessor.kind '" + kind
                            + "' (only read|write are supported; fail-closed)");
                accessors.add(new PropertyMappingRule.AccessorRule(pattern,
                        text(a, "propStyle"), kind, text(a, "appliesTo")));
            }
            List<PropertyMappingRule.ExcludeRule> excludes = new ArrayList<>();
            for (Object exc : list(node, "excludes")) {
                DynamicObject e = asDyn(exc, "exclude");
                String pattern = requireText(e, id, "exclude.pattern");
                excludes.add(new PropertyMappingRule.ExcludeRule(pattern, text(e, "owner")));
            }
            result.add(new PropertyMappingRule(id, language, accessors, excludes));
        }
        return result;
    }

    private static List<StringPropPathRule> parseStringPropPaths(DynamicObject dyn) {
        List<StringPropPathRule> result = new ArrayList<>();
        for (Object item : list(dyn, "stringPropPaths")) {
            DynamicObject node = asDyn(item, "stringPropPath");
            String id = requireId(node, "stringPropPath");
            List<StringPropPathRule.PropPathContext> contexts = new ArrayList<>();
            for (Object ctx : list(node, "contexts")) {
                DynamicObject c = asDyn(ctx, "context");
                String fileGlob = text(c, "fileGlob");
                String call = text(c, "call");
                if (StringHelper.isEmpty(fileGlob) && StringHelper.isEmpty(call)) {
                    throw new IllegalArgumentException("stringPropPath '" + id
                            + "' declares a context with neither fileGlob nor call (fail-closed)");
                }
                String role = requireText(c, id, "context.role");
                Integer argIndex = null;
                Object idx = c.prop_get("argIndex");
                if (idx instanceof Number num)
                    argIndex = num.intValue();
                else if (idx != null)
                    argIndex = Integer.parseInt(String.valueOf(idx));
                contexts.add(new StringPropPathRule.PropPathContext(fileGlob, call, argIndex,
                        text(c, "pattern"), role));
            }
            result.add(new StringPropPathRule(id, contexts));
        }
        return result;
    }

    private static List<ClassFoldRule> parseClassFolds(DynamicObject dyn) {
        List<ClassFoldRule> result = new ArrayList<>();
        for (Object item : list(dyn, "classFolds")) {
            DynamicObject node = asDyn(item, "classFold");
            String id = requireId(node, "classFold");
            String subclassPattern = requireText(node, id, "subclassPattern");
            String baseNamePattern = requireText(node, id, "baseNamePattern");

            boolean baseInGenDir = false;
            boolean sourceModelExists = false;
            Object guardObj = node.prop_get("guard");
            if (guardObj != null) {
                DynamicObject guard = asDyn(guardObj, "guard");
                baseInGenDir = bool(guard, "baseInGenDir");
                sourceModelExists = bool(guard, "sourceModelExists");
            }

            String generatedMembers = "redirect-to-base";
            Object foldObj = node.prop_get("fold");
            if (foldObj != null) {
                DynamicObject fold = asDyn(foldObj, "fold");
                String value = text(fold, "generatedMembers");
                if (!StringHelper.isEmpty(value)) {
                    if (!"redirect-to-base".equals(value))
                        throw new IllegalArgumentException("classFold '" + id
                                + "' declares unsupported fold.generatedMembers '" + value
                                + "' (only redirect-to-base is supported; fail-closed)");
                    generatedMembers = value;
                }
            }

            ClassFoldRule.OwnerModel ownerModel = null;
            Object ownerObj = node.prop_get("ownerModel");
            if (ownerObj != null) {
                DynamicObject owner = asDyn(ownerObj, "ownerModel");
                ownerModel = new ClassFoldRule.OwnerModel(text(owner, "glob"), text(owner, "linkBy"));
            }

            String generatedClass = "implementation-detail";
            Object visObj = node.prop_get("visibility");
            if (visObj != null) {
                DynamicObject vis = asDyn(visObj, "visibility");
                String value = text(vis, "generatedClass");
                if (!StringHelper.isEmpty(value)) {
                    if (!"implementation-detail".equals(value))
                        throw new IllegalArgumentException("classFold '" + id
                                + "' declares unsupported visibility.generatedClass '" + value
                                + "' (only implementation-detail is supported; fail-closed)");
                    generatedClass = value;
                }
            }

            result.add(new ClassFoldRule(id, subclassPattern, baseNamePattern,
                    new ClassFoldRule.Guard(baseInGenDir, sourceModelExists),
                    new ClassFoldRule.Fold(generatedMembers), ownerModel,
                    new ClassFoldRule.Visibility(generatedClass)));
        }
        return result;
    }

    private static List<RefactorPolicyRule> parseRefactorPolicies(DynamicObject dyn) {
        List<RefactorPolicyRule> result = new ArrayList<>();
        for (Object item : list(dyn, "refactorPolicies")) {
            DynamicObject node = asDyn(item, "refactorPolicy");
            String id = requireId(node, "refactorPolicy");
            List<RefactorPolicyRule.RenameRule> renames = new ArrayList<>();
            for (Object r : list(node, "renames")) {
                DynamicObject rn = asDyn(r, "rename");
                String target = requireText(rn, id, "rename.target");
                renames.add(new RefactorPolicyRule.RenameRule(target, text(rn, "propagate")));
            }
            List<RefactorPolicyRule.ForbiddenEditRule> forbiddenEdits = new ArrayList<>();
            for (Object f : list(node, "forbiddenEdits")) {
                DynamicObject fe = asDyn(f, "forbiddenEdit");
                String pathGlob = requireText(fe, id, "forbiddenEdit.pathGlob");
                String action = text(fe, "action");
                if (StringHelper.isEmpty(action))
                    action = "redirect-to-model";
                if (!"redirect-to-model".equals(action))
                    throw new IllegalArgumentException("refactorPolicy '" + id
                            + "' declares unsupported forbiddenEdit.action '" + action
                            + "' (only redirect-to-model is supported; fail-closed)");
                forbiddenEdits.add(new RefactorPolicyRule.ForbiddenEditRule(pathGlob, action,
                        text(fe, "hint")));
            }
            result.add(new RefactorPolicyRule(id, renames, forbiddenEdits));
        }
        return result;
    }

    private static final java.util.Set<String> CHANNEL_NAMES = java.util.Set.of("FRONTEND", "BACKEND");
    private static final java.util.Set<String> OBSERVATION_ROLES = java.util.Set.of("TEST", "OBSERVABILITY");
    private static final java.util.Set<String> READ_DEGREES = java.util.Set.of("REFERENCE", "VALUE", "DECISION");

    private static List<UsagePolicyRule> parseUsagePolicies(DynamicObject dyn) {
        List<UsagePolicyRule> result = new ArrayList<>();
        for (Object item : list(dyn, "usagePolicies")) {
            DynamicObject node = asDyn(item, "usagePolicy");
            String id = requireId(node, "usagePolicy");

            List<UsagePolicyRule.ChannelRule> channels = new ArrayList<>();
            for (Object c : list(node, "channels")) {
                DynamicObject ch = asDyn(c, "channel");
                String fileGlob = requireText(ch, id, "channel.fileGlob");
                String name = requireText(ch, id, "channel.name");
                if (!CHANNEL_NAMES.contains(name))
                    throw new IllegalArgumentException("usagePolicy '" + id
                            + "' declares unsupported channel.name '" + name
                            + "' (only FRONTEND|BACKEND are supported; fail-closed)");
                channels.add(new UsagePolicyRule.ChannelRule(fileGlob, name));
            }

            List<UsagePolicyRule.GeneratedGlob> generatedGlobs = new ArrayList<>();
            for (Object g : list(node, "generatedGlobs")) {
                DynamicObject gg = asDyn(g, "generatedGlob");
                generatedGlobs.add(new UsagePolicyRule.GeneratedGlob(
                        requireText(gg, id, "generatedGlob.glob")));
            }

            List<UsagePolicyRule.StandardAction> standardActions = new ArrayList<>();
            for (Object a : list(node, "standardActions")) {
                DynamicObject sa = asDyn(a, "standardAction");
                standardActions.add(new UsagePolicyRule.StandardAction(
                        requireText(sa, id, "standardAction.pattern"), bool(sa, "matchBases")));
            }

            List<UsagePolicyRule.ObservationExclude> observationExcludes = new ArrayList<>();
            for (Object o : list(node, "observationExcludes")) {
                DynamicObject oe = asDyn(o, "observationExclude");
                String role = requireText(oe, id, "observationExclude.role");
                if (!OBSERVATION_ROLES.contains(role))
                    throw new IllegalArgumentException("usagePolicy '" + id
                            + "' declares unsupported observationExclude.role '" + role
                            + "' (only TEST|OBSERVABILITY are supported; fail-closed)");
                String fileGlob = text(oe, "fileGlob");
                String call = text(oe, "call");
                if (StringHelper.isEmpty(fileGlob) && StringHelper.isEmpty(call)) {
                    throw new IllegalArgumentException("usagePolicy '" + id
                            + "' declares an observationExclude with neither fileGlob nor call (fail-closed)");
                }
                observationExcludes.add(new UsagePolicyRule.ObservationExclude(role, fileGlob, call));
            }

            List<UsagePolicyRule.ReadDegreeRule> readDegrees = new ArrayList<>();
            for (Object r : list(node, "readDegrees")) {
                DynamicObject rd = asDyn(r, "readDegree");
                String call = requireText(rd, id, "readDegree.call");
                String degree = requireText(rd, id, "readDegree.degree");
                if (!READ_DEGREES.contains(degree))
                    throw new IllegalArgumentException("usagePolicy '" + id
                            + "' declares unsupported readDegree.degree '" + degree
                            + "' (only REFERENCE|VALUE|DECISION are supported; fail-closed)");
                readDegrees.add(new UsagePolicyRule.ReadDegreeRule(call, degree));
            }

            result.add(new UsagePolicyRule(id, channels, generatedGlobs, standardActions,
                    observationExcludes, readDegrees));
        }
        return result;
    }

    private static DynamicObject asDyn(Object value, String what) {
        if (!(value instanceof DynamicObject dyn))
            throw new IllegalArgumentException("Expected element <" + what + "> as DynamicObject but got "
                    + (value == null ? "null" : value.getClass().getName()));
        return dyn;
    }

    private static List<Object> list(DynamicObject dyn, String prop) {
        Object value = dyn.prop_get(prop);
        if (value == null)
            return List.of();
        if (value instanceof List<?> l)
            return new ArrayList<>(l);
        return List.of(value);
    }

    private static String text(DynamicObject dyn, String prop) {
        Object value = dyn.prop_get(prop);
        return value == null ? null : String.valueOf(value);
    }

    private static boolean bool(DynamicObject dyn, String prop) {
        Object value = dyn.prop_get(prop);
        if (value instanceof Boolean b)
            return b;
        return value != null && Boolean.parseBoolean(String.valueOf(value));
    }

    private static String requireText(DynamicObject dyn, String ruleId, String what) {
        // `what` is a diagnostic label like "accessor.pattern"; the DynamicObject
        // stores the attribute under its leaf name.
        int dot = what.lastIndexOf('.');
        String prop = dot < 0 ? what : what.substring(dot + 1);
        String value = text(dyn, prop);
        if (StringHelper.isEmpty(value))
            throw new IllegalArgumentException("code-semantics rule '" + ruleId + "' requires a non-empty '"
                    + what + "' (fail-closed)");
        return value;
    }

    private static String requireId(DynamicObject dyn, String what) {
        String id = text(dyn, "id");
        if (StringHelper.isEmpty(id))
            throw new IllegalArgumentException("<" + what + "> requires a non-empty id attribute (fail-closed)");
        return id;
    }
}
