/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator;

import io.nop.actuator.collect.ActuatorGraphQLCollector;
import io.nop.actuator.model.NopActuatorResultMeta;
import io.nop.actuator.model.NopActuatorSchemaTextResult;
import io.nop.actuator.support.OutputBudget;
import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.autotest.NopTestProperty;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.exceptions.NopException;
import io.nop.autotest.junit.JunitBaseTestCase;
import io.nop.graphql.core.IGraphQLExecutionContext;
import io.nop.graphql.core.ast.GraphQLArgumentDefinition;
import io.nop.graphql.core.ast.GraphQLDefinition;
import io.nop.graphql.core.ast.GraphQLDocument;
import io.nop.graphql.core.ast.GraphQLFieldDefinition;
import io.nop.graphql.core.ast.GraphQLObjectDefinition;
import io.nop.graphql.core.ast.GraphQLOperationType;
import io.nop.graphql.core.engine.IGraphQLEngine;
import io.nop.graphql.core.schema.IGraphQLSchemaLoader;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * GraphQL schema endpoint: counts against the live loader, type-count cross assertion, shared-document
 * immutability, truncation and argument validation.
 */
@NopTestConfig(enableActionAuth = OptionalBoolean.FALSE,
        testBeansFile = "/nop/actuator/beans/test-actuator.beans.xml")
@NopTestProperty(name = "nop.core.module.disabled-module-names", value = "nop-auth")
@NopTestProperty(name = "nop.actuator.enabled", value = "true")
@NopTestProperty(name = "nop.actuator.endpoint.graphql-schema.enabled", value = "true")
public class TestActuatorGraphQLSchemaEndpoint extends JunitBaseTestCase {
    @Inject
    IGraphQLEngine graphQLEngine;

    private final AtomicInteger userSeq = new AtomicInteger();

    @Test
    public void testPositiveFields() {
        IGraphQLSchemaLoader loader = graphQLEngine.getSchemaLoader();
        Map<String, Object> data = data(execute(Map.of()));

        assertEquals("graphqlSchema", map(data.get("meta")).get("endpoint"));
        assertEquals(true, data.get("defaultsOmitted"));

        Map<String, Object> counts = map(data.get("operationCounts"));
        assertEquals(loader.getOperationDefinitions(GraphQLOperationType.query).size(), counts.get("query"));
        assertEquals(loader.getOperationDefinitions(GraphQLOperationType.mutation).size(), counts.get("mutation"));
        assertEquals(loader.getOperationDefinitions(GraphQLOperationType.subscription).size(),
                counts.get("subscription"));

        int typeCount = ((Number) data.get("typeCount")).intValue();
        assertEquals(loader.getTypeDefinitions().size(), typeCount);

        GraphQLDocument document = loader.getGraphQLDocument();
        int roots = 0;
        for (GraphQLDefinition definition : document.getDefinitions()) {
            if (definition instanceof GraphQLObjectDefinition
                    && Set.of("Query", "Mutation", "Subscription").contains(definition.getName()))
                roots++;
        }
        assertEquals(typeCount + roots, document.getDefinitions().size(),
                "the document is the type definitions plus the present root objects");

        Map<String, Object> content = map(data.get("content"));
        assertNotNull(content.get("text"));
        assertFalse(((String) content.get("text")).isEmpty());
        assertEquals("application/graphql", content.get("format"));
        assertEquals("none", content.get("redactionMode"));
        assertEquals(0, content.get("redactedCount"));

        assertTrue(loader.getBizOperationDefinitions("NopActuator").values().stream()
                .noneMatch(def -> def.getOperationType() == GraphQLOperationType.mutation
                        || def.getOperationType() == GraphQLOperationType.subscription),
                "NopActuator must expose no mutation/subscription operation");
    }

    @Test
    public void testSharedDocumentNotModified() {
        IGraphQLSchemaLoader loader = graphQLEngine.getSchemaLoader();
        String before = loader.getGraphQLDocument().toSource();
        boolean hasDefault = hasDefaultValue(loader.getGraphQLDocument());

        Map<String, Object> data = data(execute(Map.of()));
        String after = loader.getGraphQLDocument().toSource();
        assertEquals(before, after, "the shared schema document must not be modified");

        if (hasDefault) {
            assertNotEquals(before, map(data.get("content")).get("text"),
                    "the returned SDL must have parameter default values removed");
        }
    }

    @Test
    public void testTruncation() {
        Map<String, Object> data = data(execute(Map.of("maxBytes", 200)));
        Map<String, Object> content = map(data.get("content"));
        assertEquals(true, content.get("truncated"));
        assertEquals(true, map(data.get("meta")).get("truncated"));
        String text = (String) content.get("text");
        assertTrue(text.isEmpty() || text.endsWith("\n"), "truncation must respect line boundaries");
    }

    @Test
    public void testInvalidArguments() {
        assertEquals("nop.err.actuator.invalid-argument", errorCodeOf(Map.of("maxBytes", 0)));
        assertEquals("nop.err.actuator.invalid-argument", errorCodeOf(Map.of("maxBytes", -1)));
    }

    @Test
    public void testCollectorKeepsInputDocument() {
        IGraphQLSchemaLoader real = graphQLEngine.getSchemaLoader();
        GraphQLDocument document = real.getGraphQLDocument();
        String before = document.toSource();
        boolean hasDefault = hasDefaultValue(document);

        IGraphQLSchemaLoader proxy = (IGraphQLSchemaLoader) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class[]{IGraphQLSchemaLoader.class}, (p, method, args) -> {
                    switch (method.getName()) {
                        case "getGraphQLDocument":
                            return document;
                        case "getOperationDefinitions":
                            return real.getOperationDefinitions((GraphQLOperationType) args[0]);
                        case "getTypeDefinitions":
                            return real.getTypeDefinitions();
                        default:
                            throw new UnsupportedOperationException(method.getName());
                    }
                });

        NopActuatorResultMeta meta = new NopActuatorResultMeta();
        meta.setEndpoint("graphqlSchema");
        NopActuatorSchemaTextResult result = new ActuatorGraphQLCollector()
                .collectSchema(new OutputBudget(4 * 1024 * 1024), meta, proxy);

        assertEquals(before, document.toSource(), "collector must not mutate the input document");
        if (hasDefault)
            assertNotEquals(before, result.getContent().getText());
    }

    @Test
    public void testCollectorEmptyDocument() {
        GraphQLDocument empty = new GraphQLDocument();
        IGraphQLSchemaLoader loader = (IGraphQLSchemaLoader) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class[]{IGraphQLSchemaLoader.class}, (p, method, args) -> {
                    switch (method.getName()) {
                        case "getGraphQLDocument":
                            return empty;
                        case "getOperationDefinitions":
                            return List.of();
                        case "getTypeDefinitions":
                            return List.of();
                        default:
                            throw new UnsupportedOperationException(method.getName());
                    }
                });

        NopActuatorResultMeta meta = new NopActuatorResultMeta();
        meta.setEndpoint("graphqlSchema");
        NopActuatorSchemaTextResult result = new ActuatorGraphQLCollector()
                .collectSchema(new OutputBudget(1024), meta, loader);

        assertEquals(0, result.getOperationCounts().getQuery());
        assertEquals(0, result.getOperationCounts().getMutation());
        assertEquals(0, result.getOperationCounts().getSubscription());
        assertEquals(0, result.getTypeCount());
        assertEquals("", result.getContent().getText(), "an empty document must not fabricate a schema");
        assertFalse(result.getContent().isTruncated());
    }

    private boolean hasDefaultValue(GraphQLDocument document) {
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
                    if (arg.getDefaultValue() != null)
                        return true;
                }
            }
        }
        return false;
    }

    private TestUserContext admin() {
        return new TestUserContext("gql-schema-admin-" + userSeq.incrementAndGet(), "admin");
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> data(ApiResponse<?> response) {
        assertEquals(0, response.getStatus(), "expected success: " + response);
        return (Map<String, Object>) response.getData();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> map(Object value) {
        assertNotNull(value);
        return (Map<String, Object>) value;
    }

    private String errorCodeOf(Map<String, Object> args) {
        try {
            ApiResponse<?> response = execute(args);
            return response.getStatus() == 0 ? null : response.getCode();
        } catch (NopException e) {
            return e.getErrorCode();
        }
    }

    private ApiResponse<?> execute(Map<String, Object> args) {
        ApiRequest<Map<String, Object>> request = new ApiRequest<>();
        request.setData(new LinkedHashMap<>(args));
        IGraphQLExecutionContext context = graphQLEngine.newRpcContext(GraphQLOperationType.query,
                "NopActuator__graphqlSchema", request);
        context.getServiceContext().setUserContext(admin());
        return graphQLEngine.executeRpc(context);
    }
}
