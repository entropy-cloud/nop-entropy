/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.collect;

import io.nop.actuator.model.NopActuatorBeanListResult;
import io.nop.actuator.model.NopActuatorBeanSummary;
import io.nop.actuator.model.NopActuatorContent;
import io.nop.actuator.model.NopActuatorResultMeta;
import io.nop.actuator.security.ActuatorRedactor;
import io.nop.actuator.support.ActuatorCursor;
import io.nop.actuator.support.OutputBudget;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.ioc.IBeanContainer;
import io.nop.api.core.util.SourceLocation;
import io.nop.core.lang.xml.XNode;
import io.nop.ioc.api.IBeanContainerImplementor;
import io.nop.ioc.api.IBeanDefinition;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import static io.nop.actuator.NopActuatorErrors.ERR_ACTUATOR_FEATURE_DISABLED;
import static io.nop.actuator.NopActuatorErrors.ERR_ACTUATOR_NOT_SUPPORTED;

/**
 * Collects the beans endpoint views (design §7.4) from the IoC container passed in by the endpoint.
 * Summary and XML view share one source: the ids of {@code toConfigNode()}.
 */
public class ActuatorBeanCollector {
    public static final String VIEW_SUMMARY = "summary";
    public static final String VIEW_XML = "xml";

    public NopActuatorBeanListResult collectSummary(OutputBudget budget, NopActuatorResultMeta meta,
                                                    IBeanContainer container, int limit, String after) {
        IBeanContainerImplementor implementor = requireImplementor(container);
        List<String> ids = enabledBeanIds(implementor);

        NopActuatorBeanListResult result = new NopActuatorBeanListResult();
        result.setMeta(meta);
        result.setView(VIEW_SUMMARY);
        result.setTotal(ids.size());
        result.setXml(null);

        List<String> page = page(ids, after, limit);
        String lastEmitted = null;
        for (String id : page) {
            String textId = budget.consumeText(id);
            if (textId.isEmpty() && budget.isTruncated())
                break;
            result.getBeans().add(summary(implementor, budget, textId));
            lastEmitted = id;
        }
        if (lastEmitted != null && hasMore(ids, page, limit) && lastEmitted.equals(page.get(page.size() - 1))) {
            meta.setNextCursor(ActuatorCursor.encode(meta.getEndpoint(), scope(VIEW_SUMMARY), lastEmitted));
        }
        return result;
    }

    public NopActuatorBeanListResult collectXml(OutputBudget budget, NopActuatorResultMeta meta,
                                                IBeanContainer container, boolean xmlEnabled,
                                                ActuatorRedactor redactor) {
        if (!xmlEnabled)
            throw new NopException(ERR_ACTUATOR_FEATURE_DISABLED);

        IBeanContainerImplementor implementor = requireImplementor(container);
        NopActuatorBeanListResult result = new NopActuatorBeanListResult();
        result.setMeta(meta);
        result.setView(VIEW_XML);
        result.setTotal(enabledBeanIds(implementor).size());
        result.setBeans(null);

        String xml = implementor.toConfigNode().xml();
        ActuatorRedactor.RedactionResult<String> redacted = redactor.redactXml(xml);
        String redactedText = redacted.getValue() == null ? "" : redacted.getValue();
        String accepted = budget.consumeText(redactedText);

        NopActuatorContent content = new NopActuatorContent();
        content.setView(VIEW_XML);
        content.setFormat("text/xml");
        content.setText(accepted);
        content.setBytes(accepted == null ? 0 : accepted.getBytes(StandardCharsets.UTF_8).length);
        content.setRedactedCount(redacted.getRedactedCount());
        content.setRedactionMode(redacted.getMode());
        content.setTruncated(accepted == null || accepted.length() < redactedText.length() || budget.isTruncated());
        if (content.isTruncated())
            meta.setTruncated(true);

        meta.setRedactedCount(meta.getRedactedCount() + redacted.getRedactedCount());
        result.setXml(content);
        return result;
    }

    private NopActuatorBeanSummary summary(IBeanContainerImplementor container, OutputBudget budget, String id) {
        NopActuatorBeanSummary summary = new NopActuatorBeanSummary();
        summary.setId(id);

        IBeanDefinition definition = container.getBeanDefinition(id);
        if (definition == null) {
            summary.setResolved(false);
            return summary;
        }

        summary.setResolved(true);
        List<String> names = new ArrayList<>();
        if (definition.getNames() != null) {
            for (String name : definition.getNames()) {
                names.add(budget.consumeText(name));
            }
        }
        summary.setNames(names);
        summary.setScope(text(budget, definition.getScope()));

        List<String> types = new ArrayList<>();
        if (definition.getBeanTypes() != null) {
            for (Class<?> type : definition.getBeanTypes()) {
                types.add(budget.consumeText(type.getName()));
            }
        }
        summary.setBeanTypes(types);

        SourceLocation location = definition.getLocation();
        summary.setLocation(location == null ? null
                : text(budget, io.nop.actuator.support.ActuatorPathHelper.maskResolvedPath(location.toString())));
        return summary;
    }

    private IBeanContainerImplementor requireImplementor(IBeanContainer container) {
        if (!(container instanceof IBeanContainerImplementor))
            throw new NopException(ERR_ACTUATOR_NOT_SUPPORTED);
        return (IBeanContainerImplementor) container;
    }

    private List<String> enabledBeanIds(IBeanContainerImplementor container) {
        XNode node = container.toConfigNode();
        TreeSet<String> ids = new TreeSet<>();
        for (XNode bean : node.childrenByTag("bean")) {
            String id = bean.attrText("id");
            if (id != null)
                ids.add(id);
        }
        return new ArrayList<>(ids);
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

    public static String scope(String view) {
        return ActuatorCursor.scope(Map.of("view", view));
    }

    private String text(OutputBudget budget, String text) {
        if (text == null)
            return null;
        return budget == null ? text : budget.consumeText(text);
    }
}
