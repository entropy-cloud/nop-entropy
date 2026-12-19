/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.collect;

import io.nop.actuator.model.NopActuatorContent;
import io.nop.actuator.model.NopActuatorOperationArg;
import io.nop.actuator.model.NopActuatorOperationAuth;
import io.nop.actuator.model.NopActuatorOperationCounts;
import io.nop.actuator.model.NopActuatorOperationInfo;
import io.nop.actuator.model.NopActuatorOperationListResult;
import io.nop.actuator.model.NopActuatorResultMeta;
import io.nop.actuator.model.NopActuatorSchemaTextResult;
import io.nop.actuator.security.ActuatorRedactor;
import io.nop.actuator.support.ActuatorCursor;
import io.nop.actuator.support.OutputBudget;
import io.nop.api.core.auth.ActionAuthMeta;
import io.nop.api.core.exceptions.NopException;
import io.nop.graphql.core.ast.GraphQLArgumentDefinition;
import io.nop.graphql.core.ast.GraphQLDefinition;
import io.nop.graphql.core.ast.GraphQLDocument;
import io.nop.graphql.core.ast.GraphQLFieldDefinition;
import io.nop.graphql.core.ast.GraphQLObjectDefinition;
import io.nop.graphql.core.ast.GraphQLOperationType;
import io.nop.graphql.core.schema.IGraphQLSchemaLoader;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.nop.actuator.ActuatorConstants.WARN_ARGS_TRUNCATED;
import static io.nop.actuator.ActuatorConstants.WARN_MALFORMED_OPERATION_NAME;
import static io.nop.actuator.NopActuatorErrors.ERR_ACTUATOR_NOT_SUPPORTED;

/**
 * Collects the graphqlSchema/graphqlOperations data (design §7.6, §7.7) from the schema loader passed in
 * by the endpoint. It never mutates the shared schema document.
 */
public class ActuatorGraphQLCollector {
    public static final int MAX_ARGS = 64;

    private static final String OP_SEPARATOR = "__";

    public NopActuatorSchemaTextResult collectSchema(OutputBudget budget, NopActuatorResultMeta meta,
                                                     IGraphQLSchemaLoader loader) {
        GraphQLDocument document = loader.getGraphQLDocument();
        if (document == null)
            throw new NopException(ERR_ACTUATOR_NOT_SUPPORTED);

        NopActuatorSchemaTextResult result = new NopActuatorSchemaTextResult();
        result.setMeta(meta);
        result.setDefaultsOmitted(true);

        NopActuatorOperationCounts counts = new NopActuatorOperationCounts();
        counts.setQuery(loader.getOperationDefinitions(GraphQLOperationType.query).size());
        counts.setMutation(loader.getOperationDefinitions(GraphQLOperationType.mutation).size());
        counts.setSubscription(loader.getOperationDefinitions(GraphQLOperationType.subscription).size());
        result.setOperationCounts(counts);
        result.setTypeCount(loader.getTypeDefinitions().size());

        GraphQLDocument copy = document.deepClone();
        clearDefaultValues(copy);
        String source = copy.toSource();

        NopActuatorContent content = new NopActuatorContent();
        content.setView("text");
        content.setFormat("application/graphql");
        content.setRedactionMode(ActuatorRedactor.MODE_NONE);

        String accepted = budget.consumeText(source);
        if (accepted.length() < source.length()) {
            int pos = accepted.lastIndexOf('\n');
            accepted = pos < 0 ? "" : accepted.substring(0, pos + 1);
            content.setTruncated(true);
            meta.setTruncated(true);
        }
        if (budget.isTruncated()) {
            content.setTruncated(true);
            meta.setTruncated(true);
        }
        content.setText(accepted);
        content.setBytes(accepted.getBytes(StandardCharsets.UTF_8).length);
        result.setContent(content);
        return result;
    }

    public NopActuatorOperationListResult collectOperations(OutputBudget budget, NopActuatorResultMeta meta,
                                                            IGraphQLSchemaLoader loader, String opType,
                                                            String bizObjName, int limit, String after) {
        List<GraphQLOperationType> types = new ArrayList<>();
        if (opType == null) {
            types.add(GraphQLOperationType.query);
            types.add(GraphQLOperationType.mutation);
            types.add(GraphQLOperationType.subscription);
        } else {
            types.add(GraphQLOperationType.valueOf(opType));
        }

        List<OperationKey> all = new ArrayList<>();
        for (GraphQLOperationType type : types) {
            List<GraphQLFieldDefinition> definitions =
                    new ArrayList<>(loader.getOperationDefinitions(type));
            definitions.sort(Comparator.comparing(GraphQLFieldDefinition::getName));
            for (GraphQLFieldDefinition definition : definitions) {
                String name = definition.getName();
                int pos = name == null ? -1 : name.indexOf(OP_SEPARATOR);
                if (pos <= 0 || pos + OP_SEPARATOR.length() >= name.length()) {
                    addWarning(meta, WARN_MALFORMED_OPERATION_NAME);
                    continue;
                }
                String owner = name.substring(0, pos);
                if (bizObjName != null && !bizObjName.equals(owner))
                    continue;
                all.add(new OperationKey(type, name, owner,
                        name.substring(pos + OP_SEPARATOR.length()), definition));
            }
        }

        NopActuatorOperationListResult result = new NopActuatorOperationListResult();
        result.setMeta(meta);
        result.setTotal(all.size());

        List<String> keys = new ArrayList<>(all.size());
        Map<String, OperationKey> byKey = new LinkedHashMap<>();
        for (OperationKey key : all) {
            String text = key.cursorKey();
            keys.add(text);
            byKey.put(text, key);
        }

        List<String> page = page(keys, after, limit);
        String lastEmitted = null;
        for (String key : page) {
            String textKey = budget.consumeText(key);
            if (textKey.isEmpty() && budget.isTruncated())
                break;
            result.getOperations().add(toInfo(budget, byKey.get(key), meta));
            lastEmitted = key;
        }
        if (lastEmitted != null && hasMore(keys, page, limit) && lastEmitted.equals(page.get(page.size() - 1))) {
            meta.setNextCursor(ActuatorCursor.encode(meta.getEndpoint(),
                    scope(opType, bizObjName), lastEmitted));
        }
        return result;
    }

    public static String scope(String opType, String bizObjName) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("opType", opType);
        params.put("bizObjName", bizObjName);
        return ActuatorCursor.scope(params);
    }

    private NopActuatorOperationInfo toInfo(OutputBudget budget, OperationKey key,
                                            NopActuatorResultMeta meta) {
        GraphQLFieldDefinition definition = key.definition;
        NopActuatorOperationInfo info = new NopActuatorOperationInfo();
        info.setOperationType(key.type.name());
        info.setName(text(budget, key.name));
        info.setBizObjName(text(budget, key.owner));
        info.setActionName(text(budget, key.action));
        info.setDescription(text(budget, definition.getDescription()));
        info.setReturnType(text(budget, definition.getType() == null
                ? null : definition.getType().getNamedTypeName()));

        List<GraphQLArgumentDefinition> args = definition.getArguments();
        if (args != null) {
            for (int i = 0; i < args.size(); i++) {
                if (i >= MAX_ARGS) {
                    addWarning(meta, WARN_ARGS_TRUNCATED);
                    break;
                }
                GraphQLArgumentDefinition arg = args.get(i);
                NopActuatorOperationArg argInfo = new NopActuatorOperationArg();
                argInfo.setName(text(budget, arg.getName()));
                argInfo.setType(text(budget, arg.getType() == null
                        ? null : arg.getType().getNamedTypeName()));
                argInfo.setMandatory(arg.isMandatory());
                argInfo.setDescription(text(budget, arg.getDescription()));
                info.getArgs().add(argInfo);
            }
        }

        info.setAuth(auth(budget, definition.getAuth()));
        return info;
    }

    private NopActuatorOperationAuth auth(OutputBudget budget, ActionAuthMeta auth) {
        NopActuatorOperationAuth ret = new NopActuatorOperationAuth();
        if (auth == null) {
            // No declared auth is allow-access on the platform, so report it as public.
            ret.setPublicAccess(true);
            return ret;
        }

        ret.setPublicAccess(auth.isPublicAccess());
        List<String> roles = new ArrayList<>();
        if (auth.getRoles() != null) {
            for (String role : auth.getRoles()) {
                roles.add(text(budget, role));
            }
        }
        ret.setRoles(roles);

        List<List<String>> permissionSets = new ArrayList<>();
        if (auth.getPermissions() != null) {
            for (Set<String> set : auth.getPermissions()) {
                List<String> one = new ArrayList<>();
                for (String permission : set) {
                    one.add(text(budget, permission));
                }
                permissionSets.add(one);
            }
        }
        ret.setPermissionSets(permissionSets);
        ret.setSkipWhenNoAuth(auth.isSkipWhenNoAuth());
        return ret;
    }

    private void clearDefaultValues(GraphQLDocument document) {
        for (GraphQLDefinition definition : document.getDefinitions()) {
            if (!(definition instanceof GraphQLObjectDefinition))
                continue;
            GraphQLObjectDefinition object = (GraphQLObjectDefinition) definition;
            if (object.getFields() == null)
                continue;
            for (GraphQLFieldDefinition field : object.getFields()) {
                List<GraphQLArgumentDefinition> args = field.getArguments();
                if (args == null)
                    continue;
                for (GraphQLArgumentDefinition arg : args) {
                    arg.setDefaultValue(null);
                }
            }
        }
    }

    private void addWarning(NopActuatorResultMeta meta, String warning) {
        if (!meta.getWarnings().contains(warning))
            meta.getWarnings().add(warning);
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

    private static final class OperationKey {
        final GraphQLOperationType type;
        final String name;
        final String owner;
        final String action;
        final GraphQLFieldDefinition definition;

        OperationKey(GraphQLOperationType type, String name, String owner, String action,
                     GraphQLFieldDefinition definition) {
            this.type = type;
            this.name = name;
            this.owner = owner;
            this.action = action;
            this.definition = definition;
        }

        String cursorKey() {
            // The numeric rank keeps lexicographic cursor order identical to the fixed type order
            // (query -> mutation -> subscription), where plain type names would sort differently.
            return type.ordinal() + ":" + name;
        }
    }
}
