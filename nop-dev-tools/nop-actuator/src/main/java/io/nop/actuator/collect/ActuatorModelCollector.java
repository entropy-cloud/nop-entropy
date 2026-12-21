/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.collect;

import io.nop.actuator.model.NopActuatorContent;
import io.nop.actuator.model.NopActuatorErrorInfo;
import io.nop.actuator.model.NopActuatorModelDetailResult;
import io.nop.actuator.model.NopActuatorModelEntry;
import io.nop.actuator.model.NopActuatorModelInventory;
import io.nop.actuator.model.NopActuatorModelListResult;
import io.nop.actuator.model.NopActuatorModelRegistry;
import io.nop.actuator.model.NopActuatorModelTypeInfo;
import io.nop.actuator.model.NopActuatorResultMeta;
import io.nop.actuator.security.ActuatorRedactor;
import io.nop.actuator.support.ActuatorCursor;
import io.nop.actuator.support.ActuatorPathHelper;
import io.nop.actuator.support.OutputBudget;
import io.nop.actuator.support.TextLimitReader;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.util.SourceLocation;
import io.nop.core.lang.json.IJsonSerializable;
import io.nop.core.lang.json.IJsonHandler;
import io.nop.core.resource.IResource;
import io.nop.core.resource.IVirtualFileSystem;
import io.nop.core.resource.component.ComponentModelConfig;
import io.nop.core.resource.component.IResourceComponentManager;
import io.nop.core.resource.deps.ResourceDependencySet;
import io.nop.commons.util.StringHelper;

import java.util.AbstractMap;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Collects the models/model endpoint data (design §7.2, §7.3) from platform objects passed in by the
 * endpoint. No global singleton is looked up here, so missing capabilities stay unit testable.
 */
public class ActuatorModelCollector {
    public static final String MODE_REGISTRY = "registry";
    public static final String MODE_INVENTORY = "inventory";

    public static final String VIEW_META = "meta";
    public static final String VIEW_JSON = "json";
    public static final String VIEW_XML = "xml";
    public static final String VIEW_TEXT = "text";

    public static final String OMIT_CONTENT_DISABLED = "content-disabled";
    public static final String OMIT_NOT_JSON_SERIALIZABLE = "not-json-serializable";
    public static final String OMIT_BUDGET_EXHAUSTED = "budget-exhausted";

    public NopActuatorModelListResult collectRegistry(OutputBudget budget, NopActuatorResultMeta meta,
                                                      IResourceComponentManager componentManager,
                                                      int limit, String after) {
        Map<String, ComponentModelConfig> configs = componentManager.getAllModelConfigs();
        List<String> modelTypes = new ArrayList<>(configs.keySet());
        modelTypes.sort(Comparator.naturalOrder());

        NopActuatorModelListResult result = new NopActuatorModelListResult();
        result.setMeta(meta);
        result.setMode(MODE_REGISTRY);

        NopActuatorModelRegistry registry = new NopActuatorModelRegistry();
        registry.setTotal(modelTypes.size());

        List<String> page = page(modelTypes, after, limit);
        String lastEmitted = null;
        for (String modelType : page) {
            String id = budget.consumeText(modelType);
            if (id.isEmpty() && budget.isTruncated())
                break;
            registry.getModelTypes().add(toTypeInfo(budget, id, configs.get(modelType)));
            lastEmitted = modelType;
        }
        if (lastEmitted != null && hasMore(modelTypes, page, limit)
                && lastEmitted.equals(page.get(page.size() - 1))) {
            meta.setNextCursor(ActuatorCursor.encode(meta.getEndpoint(), scope(), lastEmitted));
        }
        result.setRegistry(registry);
        return result;
    }

    public NopActuatorModelListResult collectInventory(OutputBudget budget, NopActuatorResultMeta meta,
                                                       IResourceComponentManager componentManager,
                                                       IVirtualFileSystem vfs, String path, int depth,
                                                       int limit, String after, int maxEntries) {
        String normalizedPath = ActuatorPathHelper.normalizeVirtualPath(path);

        NopActuatorModelListResult result = new NopActuatorModelListResult();
        result.setMeta(meta);
        result.setMode(MODE_INVENTORY);

        NopActuatorModelInventory inventory = new NopActuatorModelInventory();
        inventory.setPath(normalizedPath);
        inventory.setDepth(depth);
        inventory.setTotal(null);

        List<Map.Entry<String, IResource>> collected = collectTree(vfs, normalizedPath, depth, maxEntries, meta);
        List<String> paths = new ArrayList<>(collected.size());
        Map<String, IResource> byPath = new TreeMap<>();
        for (Map.Entry<String, IResource> entry : collected) {
            paths.add(entry.getKey());
            byPath.put(entry.getKey(), entry.getValue());
        }

        List<String> page = page(paths, after, limit);
        String lastEmitted = null;
        for (String entryPath : page) {
            String textPath = budget.consumeText(entryPath);
            if (textPath.isEmpty() && budget.isTruncated())
                break;
            inventory.getEntries().add(toEntry(budget, textPath, byPath.get(entryPath), componentManager));
            lastEmitted = entryPath;
        }
        if (lastEmitted != null && hasMore(paths, page, limit)
                && lastEmitted.equals(page.get(page.size() - 1))) {
            meta.setNextCursor(ActuatorCursor.encode(meta.getEndpoint(), inventoryScope(normalizedPath, depth),
                    lastEmitted));
        }
        result.setInventory(inventory);
        return result;
    }

    public NopActuatorModelDetailResult collectDetail(OutputBudget budget, NopActuatorResultMeta meta,
                                                      IResourceComponentManager componentManager,
                                                      IVirtualFileSystem vfs, String path, String view,
                                                      boolean contentEnabled, ActuatorRedactor redactor,
                                                      int maxModelBytes) {
        String normalizedPath = ActuatorPathHelper.normalizeVirtualPath(path);
        IResource resource = vfs.getResource(normalizedPath, true);
        boolean exists = resource != null && resource.exists();

        NopActuatorModelDetailResult result = new NopActuatorModelDetailResult();
        result.setMeta(meta);
        result.setPath(normalizedPath);
        result.setExists(exists);
        result.setLayer(ActuatorPathHelper.classify(normalizedPath));
        result.setFileType(fileType(normalizedPath));

        ComponentModelConfig config = componentManager.getModelConfigByModelPath(normalizedPath);
        result.setModelType(config == null ? null : config.getModelType());
        result.setXdefPath(config == null ? null : config.getXdefPath());

        if (exists) {
            result.setResolvedPath(ActuatorPathHelper.maskResolvedPath(resource.getPath()));
            result.setSize(resource.length());
            result.setLastModified(resource.lastModified());
        }

        ResourceDependencySet depends;
        try {
            depends = componentManager.getModelDepends(normalizedPath);
        } catch (NopException e) {
            // No registered model type for this resource: the honest state is "not tracked".
            depends = null;
        }
        result.setTracked(depends != null);
        result.setDependencyVersion(depends == null ? null : depends.getVersion());

        if (VIEW_META.equals(view))
            return result;

        if (!exists) {
            // Design §7.3: a non-existent resource returns exists=false and no content, for every view.
            result.setContent(null);
            return result;
        }

        NopActuatorContent content = new NopActuatorContent();
        content.setView(view);
        result.setContent(content);

        if (!contentEnabled) {
            content.setOmittedReason(OMIT_CONTENT_DISABLED);
            content.setRedactionMode(ActuatorRedactor.MODE_NONE);
            return result;
        }

        // plan 2650 (F-nop-actuator-01): the /_ blacklist is not a whitelist. Content is only
        // served for registered model types and plain-text docs; configuration/secret shapes
        // (application/bootstrap config, *.yaml/*.yml/*.properties/*.beans.xml/*.env and
        // key material) are refused explicitly.
        if (!contentAllowed(normalizedPath, config)) {
            content.setOmittedReason("path-not-allowed");
            content.setRedactionMode(ActuatorRedactor.MODE_NONE);
            return result;
        }

        if (VIEW_JSON.equals(view)) {
            fillJsonContent(content, result, normalizedPath, componentManager, budget, redactor, maxModelBytes);
        } else {
            fillTextContent(content, result, resource, view, budget, redactor, maxModelBytes);
        }
        return result;
    }

    private void fillJsonContent(NopActuatorContent content, NopActuatorModelDetailResult result,
                                 String path, IResourceComponentManager componentManager,
                                 OutputBudget budget, ActuatorRedactor redactor, int maxModelBytes) {
        content.setFormat("application/json");
        Object model;
        try {
            model = componentManager.loadComponentModel(path);
        } catch (Exception e) {
            result.setLoadError(errorInfo(e, redactor));
            result.setContent(null);
            return;
        }

        if (!(model instanceof IJsonSerializable)) {
            content.setOmittedReason(OMIT_NOT_JSON_SERIALIZABLE);
            content.setRedactionMode(ActuatorRedactor.MODE_NONE);
            return;
        }

        int cap = Math.min(budget.getRemainingBytes(), maxModelBytes);
        if (cap <= 0) {
            content.setOmittedReason(OMIT_BUDGET_EXHAUSTED);
            content.setRedactionMode(ActuatorRedactor.MODE_NONE);
            content.setTruncated(true);
            result.getMeta().setTruncated(true);
            return;
        }

        // Length-limited writer: the model streams into the handler, no full JSON object or full string is
        // materialized before the bound applies (design §7.3).
        BoundedJsonHandler handler = new BoundedJsonHandler(cap, redactor);
        ((IJsonSerializable) model).serializeToJson(handler);
        String text = handler.getText();
        applyText(content, budget, text, ActuatorRedactor.MODE_STRUCTURED);
        content.setRedactedCount(handler.getRedactedCount());
        result.getMeta().setRedactedCount(result.getMeta().getRedactedCount() + handler.getRedactedCount());
        if (handler.isTruncated()) {
            content.setTruncated(true);
            result.getMeta().setTruncated(true);
        }
    }

    private void fillTextContent(NopActuatorContent content, NopActuatorModelDetailResult result,
                                 IResource resource, String view, OutputBudget budget,
                                 ActuatorRedactor redactor, int maxModelBytes) {
        content.setFormat(VIEW_XML.equals(view) ? "text/xml" : "text/plain");

        int cap = Math.min(budget.getRemainingBytes(), maxModelBytes);
        if (cap <= 0) {
            content.setOmittedReason(OMIT_BUDGET_EXHAUSTED);
            content.setRedactionMode(ActuatorRedactor.MODE_NONE);
            content.setTruncated(true);
            result.getMeta().setTruncated(true);
            return;
        }

        TextLimitReader.TextReadResult read;
        try {
            read = TextLimitReader.read(resource.getInputStream(), cap);
        } catch (NopException e) {
            content.setOmittedReason("format-unsupported");
            content.setRedactionMode(ActuatorRedactor.MODE_NONE);
            result.setLoadError(errorInfo(e, redactor));
            result.setContent(null);
            return;
        }

        ActuatorRedactor.RedactionResult<String> redacted = VIEW_XML.equals(view)
                ? redactor.redactXml(read.getText()) : redactor.redactText(read.getText());
        String text = redacted.getValue() == null ? "" : redacted.getValue();
        applyText(content, budget, text, redacted.getMode());
        content.setRedactedCount(redacted.getRedactedCount());
        result.getMeta().setRedactedCount(result.getMeta().getRedactedCount() + redacted.getRedactedCount());
        if (read.isTruncated()) {
            content.setTruncated(true);
            result.getMeta().setTruncated(true);
        }
    }

    private void applyText(NopActuatorContent content, OutputBudget budget, String text, String mode) {
        String accepted = budget.consumeText(text);
        content.setText(accepted);
        content.setBytes(accepted == null ? 0 : accepted.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
        content.setRedactionMode(mode);
        if (accepted != null && text != null && accepted.length() < text.length()) {
            content.setTruncated(true);
        }
        if (budget.isTruncated()) {
            content.setTruncated(true);
        }
    }

    private List<Map.Entry<String, IResource>> collectTree(IVirtualFileSystem vfs, String root, int depth,
                                                           int maxEntries, NopActuatorResultMeta meta) {
        List<Map.Entry<String, IResource>> collected = new ArrayList<>();
        List<Map.Entry<String, IResource>> level = children(vfs, root);

        int currentDepth = 1;
        while (currentDepth <= depth && !level.isEmpty()) {
            List<Map.Entry<String, IResource>> next = new ArrayList<>();
            for (Map.Entry<String, IResource> entry : level) {
                if (collected.size() >= maxEntries) {
                    meta.setTruncated(true);
                    return collected;
                }
                collected.add(entry);
                if (currentDepth < depth && entry.getValue().isDirectory()) {
                    next.addAll(children(vfs, entry.getKey()));
                }
            }
            level = next;
            currentDepth++;
        }

        if (collected.size() >= maxEntries)
            meta.setTruncated(true);
        return collected;
    }

    private List<Map.Entry<String, IResource>> children(IVirtualFileSystem vfs, String path) {
        List<? extends IResource> resources = vfs.getChildren(path);
        List<Map.Entry<String, IResource>> ret = new ArrayList<>();
        if (resources == null)
            return ret;

        String prefix = path.endsWith("/") ? path : path + "/";
        for (IResource resource : resources) {
            ret.add(new AbstractMap.SimpleEntry<>(prefix + resource.getName(), resource));
        }
        ret.sort(Comparator.comparing(Map.Entry::getKey));
        return ret;
    }

    private NopActuatorModelTypeInfo toTypeInfo(OutputBudget budget, String modelType,
                                                ComponentModelConfig config) {
        NopActuatorModelTypeInfo info = new NopActuatorModelTypeInfo();
        info.setModelType(modelType);
        if (config == null)
            return info;

        info.setXdefPath(text(budget, config.getXdefPath()));
        info.setXdslFileType(text(budget, config.getXdslFileType()));
        info.setPrimaryLoaderFileType(text(budget, config.getPrimaryLoaderFileType()));
        info.setPrimarySaverFileType(text(budget, config.getPrimarySaverFileType()));
        info.setSupportVersion(config.isSupportVersion());
        info.setResolveInDir(text(budget, config.getResolveInDir()));

        Map<String, ComponentModelConfig.LoaderConfig> loaders = config.getLoaders();
        if (loaders != null) {
            for (String fileType : loaders.keySet()) {
                info.getFileTypes().add(text(budget, fileType));
            }
        }
        Map<String, ?> transformers = config.getTransformers();
        if (transformers != null) {
            for (String name : transformers.keySet()) {
                info.getTransformerNames().add(text(budget, name));
            }
        }
        return info;
    }

    private static final java.util.Set<String> TEXT_DOC_SUFFIXES =
            java.util.Set.of("txt", "md", "log", "adoc");

    private static final java.util.Set<String> DENIED_SUFFIXES =
            java.util.Set.of("yaml", "yml", "properties", "beans.xml", "env",
                    "pem", "key", "p12", "pfx", "jks", "keystore", "crt", "cer");

    /**
     * plan 2650 (F-nop-actuator-01): whitelist, not blacklist — a path is content-readable
     * when it is a registered model type or a plain-text doc, and never when it matches a
     * configuration/secret shape (segment starting with application./bootstrap./nop-config.,
     * or a denied suffix such as *.beans.xml / *.pem / *.env).
     */
    static boolean contentAllowed(String path, ComponentModelConfig config) {
        String lower = path.toLowerCase(java.util.Locale.ROOT);
        String fileName = lower.substring(lower.lastIndexOf('/') + 1);
        if (fileName.startsWith("application.") || fileName.startsWith("bootstrap.")
                || fileName.startsWith("nop-config."))
            return false;
        int dot = fileName.lastIndexOf('.');
        String suffix = dot >= 0 ? fileName.substring(dot + 1) : "";
        if (DENIED_SUFFIXES.contains(suffix))
            return false;
        if (config != null)
            return true;
        return TEXT_DOC_SUFFIXES.contains(suffix);
    }

    private NopActuatorModelEntry toEntry(OutputBudget budget, String path, IResource resource,
                                          IResourceComponentManager componentManager) {
        NopActuatorModelEntry entry = new NopActuatorModelEntry();
        entry.setPath(path);
        entry.setResolvedPath(text(budget, ActuatorPathHelper.maskResolvedPath(resource.getPath())));
        entry.setLayer(ActuatorPathHelper.classify(resource.getPath()));
        ComponentModelConfig config = componentManager.getModelConfigByModelPath(path);
        entry.setModelType(config == null ? null : text(budget, config.getModelType()));
        entry.setFileType(text(budget, fileType(path)));
        entry.setSize(resource.length());
        entry.setLastModified(resource.lastModified());
        return entry;
    }

    private List<String> page(List<String> keys, String after, int limit) {
        List<String> ret = new ArrayList<>();
        for (String key : keys) {
            if (after != null && key.compareTo(after) <= 0)
                continue;
            if (ret.size() >= limit)
                break;
            ret.add(key);
        }
        return ret;
    }

    private boolean hasMore(List<String> keys, List<String> pageKeys, int limit) {
        if (pageKeys.size() < limit)
            return false;
        String last = pageKeys.get(pageKeys.size() - 1);
        for (String key : keys) {
            if (key.compareTo(last) > 0)
                return true;
        }
        return false;
    }

    private String scope() {
        return ActuatorCursor.scope(Map.of("mode", MODE_REGISTRY));
    }

    private String inventoryScope(String path, int depth) {
        Map<String, Object> params = new java.util.LinkedHashMap<>();
        params.put("mode", MODE_INVENTORY);
        params.put("path", path);
        params.put("depth", depth);
        return ActuatorCursor.scope(params);
    }

    private static String fileType(String path) {
        String name = path;
        int slash = name.lastIndexOf('/');
        if (slash >= 0)
            name = name.substring(slash + 1);
        int dot = name.indexOf('.');
        return dot < 0 ? null : name.substring(dot + 1);
    }

    private static final java.util.regex.Pattern FILE_URI_IN_MESSAGE = java.util.regex.Pattern
            .compile("(?:jar:)?file:/\\S*");

    static NopActuatorErrorInfo errorInfo(Exception e, ActuatorRedactor redactor) {
        String code = e instanceof NopException ? ((NopException) e).getErrorCode()
                : "nop.err.actuator.read-failed";
        String message;
        if (e instanceof NopException) {
            // Design §6.4 promises no file content: drop file:/jar:file: URIs and run the message
            // through the value-shape redactor before it reaches the caller.
            String raw = e.getMessage() == null ? "" : e.getMessage();
            message = FILE_URI_IN_MESSAGE.matcher(redactor.redactValue(raw)).replaceAll("");
        } else {
            // Arbitrary exception messages may embed I/O details (paths, URIs) — never forward them.
            message = "Failed to load model";
        }
        if (message.length() > 200)
            message = message.substring(0, 200);
        return new NopActuatorErrorInfo(code, message);
    }

    private String text(OutputBudget budget, String text) {
        if (text == null)
            return null;
        return budget == null ? text : budget.consumeText(text);
    }

    /**
     * Length-limited JSON writer (design §7.3). The model streams itself through {@link IJsonHandler} while
     * the writer enforces a UTF-8 byte cap, applies the redaction rules as it writes, and never builds the
     * full JSON string before the bound applies.
     */
    private static final class BoundedJsonHandler implements IJsonHandler {
        private final StringBuilder out = new StringBuilder();
        private final int maxBytes;
        private final ActuatorRedactor redactor;
        private final Deque<Boolean> firstPending = new ArrayDeque<>();

        private int bytes;
        private boolean truncated;
        private boolean keyPending;
        private int redactedCount;
        private int suppressDepth;
        private boolean pendingSecret;

        BoundedJsonHandler(int maxBytes, ActuatorRedactor redactor) {
            this.maxBytes = maxBytes;
            this.redactor = redactor;
        }

        String getText() {
            return out.toString();
        }

        int getRedactedCount() {
            return redactedCount;
        }

        boolean isTruncated() {
            return truncated;
        }

        @Override
        public Object endDoc() {
            return out.toString();
        }

        @Override
        public IJsonHandler comment(String comment) {
            return this;
        }

        @Override
        public IJsonHandler beginObject(SourceLocation loc) {
            begin("{");
            return this;
        }

        @Override
        public IJsonHandler endObject() {
            end("}");
            return this;
        }

        @Override
        public IJsonHandler key(String name) {
            if (suppressDepth > 0)
                return this;

            if (!firstPending.isEmpty()) {
                if (!firstPending.peek())
                    append(",");
                firstPending.pop();
                firstPending.push(false);
            }
            append(quote(name));
            append(":");
            keyPending = true;
            if (redactor != null && redactor.matchesSecretName(name))
                pendingSecret = true;
            return this;
        }

        @Override
        public IJsonHandler value(SourceLocation loc, Object value) {
            if (suppressDepth > 0)
                return this;

            if (pendingSecret) {
                pendingSecret = false;
                redactedCount++;
                beforeValue();
                append("\"***\"");
                return this;
            }

            if (value instanceof IJsonSerializable) {
                ((IJsonSerializable) value).serializeToJson(this);
                return this;
            }
            if (value instanceof Map) {
                beginObject(loc);
                for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
                    key(String.valueOf(entry.getKey()));
                    value(null, entry.getValue());
                }
                endObject();
                return this;
            }
            if (value instanceof Collection) {
                beginArray(loc);
                for (Object item : (Collection<?>) value) {
                    value(null, item);
                }
                endArray();
                return this;
            }

            beforeValue();
            if (value == null) {
                append("null");
            } else if (value instanceof String) {
                String text = (String) value;
                if (redactor != null) {
                    String redacted = redactor.redactValue(text);
                    if (!Objects.equals(redacted, text))
                        redactedCount++;
                    text = redacted;
                }
                append(quote(text));
            } else if (value instanceof Number || value instanceof Boolean) {
                append(value.toString());
            } else {
                append(quote(String.valueOf(value)));
            }
            return this;
        }

        @Override
        public IJsonHandler beginArray(SourceLocation loc) {
            begin("[");
            return this;
        }

        @Override
        public IJsonHandler endArray() {
            end("]");
            return this;
        }

        private void begin(String open) {
            if (suppressDepth > 0) {
                suppressDepth++;
                return;
            }
            if (pendingSecret) {
                pendingSecret = false;
                redactedCount++;
                suppressDepth = 1;
                return;
            }
            beforeValue();
            append(open);
            firstPending.push(true);
        }

        private void end(String close) {
            if (suppressDepth > 0) {
                suppressDepth--;
                return;
            }
            if (!firstPending.isEmpty())
                firstPending.pop();
            append(close);
        }

        private void beforeValue() {
            if (keyPending) {
                keyPending = false;
                return;
            }
            if (!firstPending.isEmpty()) {
                if (!firstPending.peek())
                    append(",");
                firstPending.pop();
                firstPending.push(false);
            }
        }

        private boolean append(String token) {
            if (truncated)
                return false;
            int length = utf8Length(token);
            if (bytes + length > maxBytes) {
                truncated = true;
                return false;
            }
            out.append(token);
            bytes += length;
            return true;
        }

        private static int utf8Length(String text) {
            int length = 0;
            for (int i = 0; i < text.length(); ) {
                int codePoint = text.codePointAt(i);
                length += OutputBudget.utf8Length(codePoint);
                i += Character.charCount(codePoint);
            }
            return length;
        }

        private static String quote(String text) {
            return '"' + StringHelper.escapeJson(text) + '"';
        }
    }

}
