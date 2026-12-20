/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.collect;

import io.nop.actuator.model.NopActuatorLayerRef;
import io.nop.actuator.model.NopActuatorResultMeta;
import io.nop.actuator.model.NopActuatorVfsEntry;
import io.nop.actuator.model.NopActuatorVfsEntryResult;
import io.nop.actuator.support.ActuatorCursor;
import io.nop.actuator.support.ActuatorPathHelper;
import io.nop.actuator.support.OutputBudget;
import io.nop.core.resource.IResource;
import io.nop.core.resource.IVirtualFileSystem;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Collects the vfs endpoint (design §7.8) from the virtual file system passed in by the endpoint. Reads
 * metadata only, never content.
 */
public class ActuatorVfsCollector {
    public NopActuatorVfsEntryResult collect(OutputBudget budget, NopActuatorResultMeta meta,
                                             IVirtualFileSystem vfs, String path, int depth, boolean stat,
                                             int limit, String after, int maxEntries) {
        String normalizedPath = ActuatorPathHelper.normalizeVirtualPath(path);
        IResource root = vfs.getResource(normalizedPath, true);
        boolean exists = root != null && root.exists();

        NopActuatorVfsEntryResult result = new NopActuatorVfsEntryResult();
        result.setMeta(meta);
        result.setPath(normalizedPath);
        result.setExists(exists);
        result.setLayer(ActuatorPathHelper.classify(normalizedPath));
        result.setTotal(null);

        if (!exists)
            return result;

        result.setResolvedPath(text(budget, ActuatorPathHelper.maskResolvedPath(root.getPath())));
        if (!root.isDirectory())
            return result;

        result.setDirectory(true);

        List<Node> collected = collectTree(vfs, normalizedPath, depth, maxEntries, meta);
        List<String> paths = new ArrayList<>(collected.size());
        Map<String, Node> byPath = new LinkedHashMap<>();
        for (Node node : collected) {
            paths.add(node.path);
            byPath.put(node.path, node);
        }

        List<String> page = page(paths, after, limit);
        String lastEmitted = null;
        for (String entryPath : page) {
            String textPath = budget.consumeText(entryPath);
            if (textPath.isEmpty() && budget.isTruncated())
                break;
            result.getChildren().add(entry(budget, byPath.get(entryPath), textPath, stat));
            lastEmitted = entryPath;
        }
        if (lastEmitted != null && hasMore(paths, page, limit) && lastEmitted.equals(page.get(page.size() - 1))) {
            meta.setNextCursor(ActuatorCursor.encode(meta.getEndpoint(), scope(normalizedPath, depth, stat),
                    lastEmitted));
        }
        return result;
    }

    public static String scope(String path, int depth, boolean stat) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("path", path);
        params.put("depth", depth);
        params.put("stat", stat);
        return ActuatorCursor.scope(params);
    }

    private NopActuatorVfsEntry entry(OutputBudget budget, Node node, String path, boolean stat) {
        IResource resource = node.resource;
        NopActuatorVfsEntry entry = new NopActuatorVfsEntry();
        entry.setName(text(budget, resource.getName()));
        entry.setPath(path);
        entry.setExists(true);
        entry.setDirectory(resource.isDirectory());
        entry.setResolvedPath(text(budget, ActuatorPathHelper.maskResolvedPath(resource.getPath())));
        entry.setLayer(ActuatorPathHelper.classify(resource.getPath()));
        if (stat) {
            entry.setSize(resource.length());
            entry.setLastModified(resource.lastModified());
        }
        return entry;
    }

    private List<Node> collectTree(IVirtualFileSystem vfs, String root, int depth, int maxEntries,
                                   NopActuatorResultMeta meta) {
        List<Node> collected = new ArrayList<>();
        List<Node> level = children(vfs, root);

        int currentDepth = 1;
        while (currentDepth <= depth && !level.isEmpty()) {
            List<Node> next = new ArrayList<>();
            for (Node node : level) {
                if (collected.size() >= maxEntries) {
                    meta.setTruncated(true);
                    return collected;
                }
                collected.add(node);
                if (currentDepth < depth && node.resource.isDirectory()) {
                    next.addAll(children(vfs, node.path));
                }
            }
            level = next;
            currentDepth++;
        }
        if (collected.size() >= maxEntries)
            meta.setTruncated(true);
        return collected;
    }

    private List<Node> children(IVirtualFileSystem vfs, String path) {
        List<? extends IResource> resources = vfs.getChildren(path);
        List<Node> ret = new ArrayList<>();
        if (resources == null)
            return ret;
        String prefix = path.endsWith("/") ? path : path + "/";
        for (IResource resource : resources) {
            ret.add(new Node(prefix + resource.getName(), resource));
        }
        ret.sort(Comparator.comparing(node -> node.path));
        return ret;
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

    private String text(OutputBudget budget, String text) {
        if (text == null)
            return null;
        return budget == null ? text : budget.consumeText(text);
    }

    private static final class Node {
        final String path;
        final IResource resource;

        Node(String path, IResource resource) {
            this.path = path;
            this.resource = resource;
        }
    }
}
