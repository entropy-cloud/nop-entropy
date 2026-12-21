/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.collect;

import io.nop.actuator.model.NopActuatorConfigEntry;
import io.nop.actuator.model.NopActuatorConfigListResult;
import io.nop.actuator.model.NopActuatorResultMeta;
import io.nop.actuator.security.ActuatorRedactor;
import io.nop.actuator.support.ActuatorCursor;
import io.nop.actuator.support.OutputBudget;
import io.nop.api.core.config.DefaultConfigReference;
import io.nop.api.core.config.IConfigProvider;
import io.nop.api.core.config.IConfigReference;
import io.nop.api.core.util.SourceLocation;
import io.nop.api.core.util.StaticValue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Collects the config endpoint (design §7.5) from the config provider passed in by the endpoint. Name
 * based masking wins over value shape; masked entries never return the value or the default.
 */
public class ActuatorConfigCollector {
    public static final String MASK_SECRET_NAME = "secret-name";
    public static final String MASK_SECRET_SHAPE = "secret-shape";
    public static final String MASK_URL_USERINFO = "url-userinfo";
    public static final String MASK_EMBEDDED_CREDENTIAL = "embedded-credential";

    public NopActuatorConfigListResult collect(OutputBudget budget, NopActuatorResultMeta meta,
                                               IConfigProvider provider, String name, String prefix,
                                               boolean includeValues, boolean includeStatic, int limit,
                                               String after, int maxValueLength, ActuatorRedactor redactor) {
        Map<String, Object> all = new LinkedHashMap<>();
        Map<String, DefaultConfigReference<?>> references = provider.getConfigReferences();
        if (references != null) {
            for (Map.Entry<String, DefaultConfigReference<?>> entry : new TreeMap<>(references).entrySet()) {
                all.put(entry.getKey(), entry.getValue());
            }
        }
        if (includeStatic) {
            Map<String, StaticValue<?>> statics = provider.getStaticConfigValues();
            if (statics != null) {
                for (Map.Entry<String, StaticValue<?>> entry : new TreeMap<>(statics).entrySet()) {
                    // A static value is authoritative for its name: it is not dynamic and has no location.
                    all.put(entry.getKey(), entry.getValue());
                }
            }
        }

        List<String> names = new ArrayList<>();
        for (String key : all.keySet()) {
            if (name != null && !name.equals(key))
                continue;
            if (prefix != null && !key.startsWith(prefix))
                continue;
            names.add(key);
        }

        NopActuatorConfigListResult result = new NopActuatorConfigListResult();
        result.setMeta(meta);
        result.setTotal(names.size());

        List<String> page = page(names, after, limit);
        String lastEmitted = null;
        for (String key : page) {
            String textName = budget.consumeText(key);
            if (textName.isEmpty() && budget.isTruncated())
                break;
            result.getEntries().add(entry(all.get(key), textName, includeValues, maxValueLength,
                    redactor, budget, meta));
            lastEmitted = key;
        }
        if (lastEmitted != null && hasMore(names, page, limit) && lastEmitted.equals(page.get(page.size() - 1))) {
            meta.setNextCursor(ActuatorCursor.encode(meta.getEndpoint(),
                    scope(name, prefix, includeValues, includeStatic), lastEmitted));
        }
        return result;
    }

    public static String scope(String name, String prefix, boolean includeValues, boolean includeStatic) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("name", name);
        params.put("prefix", prefix);
        params.put("includeValues", includeValues);
        params.put("includeStatic", includeStatic);
        return ActuatorCursor.scope(params);
    }

    private NopActuatorConfigEntry entry(Object config, String name, boolean includeValues,
                                         int maxValueLength, ActuatorRedactor redactor,
                                         OutputBudget budget, NopActuatorResultMeta meta) {
        NopActuatorConfigEntry entry = new NopActuatorConfigEntry();
        entry.setName(name);

        Object rawValue;
        Object rawDefault;
        SourceLocation location;
        boolean dynamic;
        boolean staticValue;
        if (config instanceof IConfigReference) {
            IConfigReference<?> reference = (IConfigReference<?>) config;
            entry.setType(text(budget, reference.getValueType() == null
                    ? null : reference.getValueType().getCanonicalName()));
            rawValue = reference.get();
            rawDefault = reference.getDefaultValue();
            location = reference.getLocation();
            dynamic = reference.isDynamic();
            staticValue = false;
        } else {
            StaticValue<?> value = (StaticValue<?>) config;
            Object staticObject = value.get();
            entry.setType(text(budget, staticObject == null ? null : staticObject.getClass().getCanonicalName()));
            rawValue = staticObject;
            rawDefault = null;
            location = null;
            dynamic = false;
            staticValue = true;
        }

        entry.setDynamic(dynamic);
        entry.setStaticValue(staticValue);

        int redacted = 0;
        String locationText = location == null ? null : location.toString();
        if (locationText != null) {
            String redactedLocation = redactor.redactValue(locationText);
            if (!Objects.equals(redactedLocation, locationText)) {
                locationText = redactedLocation;
                redacted++;
            }
        }
        entry.setLocation(text(budget, locationText));

        String value = toText(rawValue);
        String defaultValue = toText(rawDefault);
        String maskReason = redactor.matchesSecretName(name) ? MASK_SECRET_NAME : null;
        boolean masked = maskReason != null;

        if (masked) {
            if (value != null)
                redacted++;
            if (defaultValue != null)
                redacted++;
            value = null;
            defaultValue = null;
        } else {
            String valueMask = shapeMask(redactor, value);
            if (valueMask != null) {
                maskReason = valueMask;
                masked = true;
                redacted++;
                if (defaultValue != null)
                    redacted++;
                value = null;
                defaultValue = null;
            } else {
                String defaultMask = shapeMask(redactor, defaultValue);
                if (defaultMask != null) {
                    maskReason = defaultMask;
                    masked = true;
                    defaultValue = null;
                    redacted++;
                }
            }
        }

        if (!includeValues) {
            entry.setValue(null);
            entry.setDefaultValue(null);
            entry.setValueOmitted(true);
            entry.setMasked(false);
            entry.setMaskReason(null);
        } else {
            if (value != null && maxValueLength >= 0 && value.length() > maxValueLength) {
                value = value.substring(0, maxValueLength);
                entry.setValueTruncated(true);
            }
            entry.setValue(text(budget, value));
            entry.setDefaultValue(text(budget, defaultValue));
            entry.setValueOmitted(masked);
            entry.setMasked(masked);
            entry.setMaskReason(maskReason);
        }

        meta.setRedactedCount(meta.getRedactedCount() + redacted);
        return entry;
    }

    static String shapeMask(ActuatorRedactor redactor, String value) {
        if (value == null || value.isEmpty())
            return null;
        if (Objects.equals(redactor.redactValue(value), value))
            return null;
        if (value.contains("://") && value.indexOf('@') > value.indexOf("://"))
            return MASK_URL_USERINFO;
        // Single source of truth for the inline credential shape: the redactor's own (?i) rule,
        // so the mask reason can never drift from the masking decision.
        if (ActuatorRedactor.matchesInlineCredential(value))
            return MASK_EMBEDDED_CREDENTIAL;
        return MASK_SECRET_SHAPE;
    }

    private String toText(Object value) {
        return value == null ? null : String.valueOf(value);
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
}
