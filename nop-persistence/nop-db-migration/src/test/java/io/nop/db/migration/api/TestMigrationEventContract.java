/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The contract tests of the migration observability SPI (plan 2682 WI20 Phase 1):
 * <ul>
 * <li>the event type set is frozen to the design 04:404 list (fourteen types, no extension);</li>
 * <li>payload field completeness per event type (the D3 field contract, machine-checked by the
 * builder);</li>
 * <li>listener exceptions are swallowed with a degraded audit record and never affect the
 * publisher or subsequent listeners;</li>
 * <li>delivery order follows publish order (the sequence-assertion precedent reused by the
 * Phase 2 wiring tests);</li>
 * <li>with no listener registered the default SLF4J face still logs every event (no silent
 * skip).</li>
 * </ul>
 */
class TestMigrationEventContract {

    private MigrationListenerRegistry registry;
    private MigrationEventPublisher publisher;
    private ListAppender<ILoggingEvent> appender;
    private Logger defaultListenerLogger;
    private Logger publisherLogger;

    @BeforeEach
    void setUp() {
        registry = new MigrationListenerRegistry();
        publisher = new MigrationEventPublisher(registry);
        appender = new ListAppender<>();
        appender.start();
        defaultListenerLogger = (Logger) LoggerFactory.getLogger(Slf4jMigrationEventListener.class);
        defaultListenerLogger.addAppender(appender);
        publisherLogger = (Logger) LoggerFactory.getLogger(MigrationEventPublisher.class);
        publisherLogger.addAppender(appender);
    }

    @AfterEach
    void tearDown() {
        defaultListenerLogger.detachAppender(appender);
        publisherLogger.detachAppender(appender);
    }

    /** The frozen event type vocabulary: design 04:404, exactly these fourteen. */
    @Test
    void testEventTypeSetIsFrozenToDesign04List() {
        Set<String> names = new HashSet<>();
        for (MigrationEventType type : MigrationEventType.values()) {
            names.add(type.name());
        }
        assertEquals(new HashSet<>(Arrays.asList(
                "COMMAND_STARTED", "COMMAND_FINISHED",
                "MIGRATION_STARTED", "MIGRATION_SUCCEEDED", "MIGRATION_FAILED", "MIGRATION_DIRTY",
                "CHANGE_STARTED", "CHANGE_SUCCEEDED", "CHANGE_FAILED", "CHANGE_COMPENSATED",
                "ROLLBACK", "REPAIR", "BASELINE", "FAKE")), names);
        assertEquals(14, MigrationEventType.values().length);

        for (MigrationEventType type : MigrationEventType.values()) {
            assertTrue(type.isCommandLevel() || type.isMigrationLevel() || type.isChangeLevel()
                    || type.isAudit(), type + " must belong to exactly one level");
            if (type.requiresErrorCode()) {
                assertTrue(type == MigrationEventType.MIGRATION_FAILED
                        || type == MigrationEventType.MIGRATION_DIRTY
                        || type == MigrationEventType.CHANGE_FAILED);
            }
        }
    }

    /** Every event type builds with its required D3 fields; completeness is machine-checked. */
    @Test
    void testPayloadFieldCompleteness() {
        for (MigrationEventType type : MigrationEventType.values()) {
            MigrationEvent event = completeBuilder(type).build();
            assertEquals(type, event.getType());
            assertEquals("default", event.getQuerySpace());
            assertTrue(event.getTimestamp() > 0, "timestamp comes from the platform clock face");

            if (type.isMigrationLevel() || type.isChangeLevel() || type.isAudit()) {
                assertEquals("1.0.0", event.getVersion());
            } else {
                assertNull(event.getVersion(), "command events carry no version");
            }
            if (type.isChangeLevel()) {
                assertEquals("c0", event.getChangeId());
                assertEquals("createTable", event.getChangeType());
            } else {
                assertNull(event.getChangeId(), type + " carries no changeId");
            }
            if (type.isMigrationLevel() || type.isChangeLevel() || type.isAudit()) {
                assertEquals("RUNNING", event.getFromState());
                assertEquals("SUCCEEDED", event.getToState());
            }
            if (type.requiresErrorCode()) {
                assertEquals("ERR_DB_MIGRATION_TEST", event.getErrorCode());
            } else {
                assertNull(event.getErrorCode());
            }
        }
    }

    /** Missing required fields are typed rejections at build time, never silent nulls. */
    @Test
    void testBuilderRejectsIncompletePayloads() {
        assertThrows(IllegalArgumentException.class,
                () -> MigrationEvent.builder(MigrationEventType.CHANGE_STARTED)
                        .querySpace("default").version("1.0.0")
                        .fromState("RUNNING").toState("SUCCEEDED").build(),
                "change events require changeId and changeType");
        assertThrows(IllegalArgumentException.class,
                () -> MigrationEvent.builder(MigrationEventType.MIGRATION_FAILED)
                        .querySpace("default").version("1.0.0")
                        .fromState("RUNNING").toState("FAILED").build(),
                "failure events require errorCode");
        assertThrows(IllegalArgumentException.class,
                () -> MigrationEvent.builder(MigrationEventType.MIGRATION_STARTED)
                        .querySpace("default").version("1.0.0").toState("RUNNING").build(),
                "migration edges require fromState");
        assertThrows(IllegalArgumentException.class,
                () -> MigrationEvent.builder(MigrationEventType.ROLLBACK)
                        .querySpace("default").version("1.0.0").build(),
                "audit events carry the terminal state");
        assertThrows(IllegalArgumentException.class,
                () -> MigrationEvent.builder(MigrationEventType.COMMAND_STARTED).build(),
                "querySpace is always required");
        assertThrows(IllegalArgumentException.class,
                () -> MigrationEvent.builder(null),
                "a null event type is a typed rejection");
        assertThrows(IllegalArgumentException.class,
                () -> completeBuilder(MigrationEventType.MIGRATION_SUCCEEDED).durationMs(-1L).build(),
                "negative duration is a typed rejection");
    }

    /** Delivery order follows publish order (the Phase 2 sequence-assertion precedent). */
    @Test
    void testListenersReceiveEventsInPublishOrder() {
        RecordingListener first = new RecordingListener("first");
        RecordingListener second = new RecordingListener("second");
        registry.addListener(first);
        registry.addListener(second);

        publisher.publish(completeBuilder(MigrationEventType.COMMAND_STARTED).build());
        publisher.publish(completeBuilder(MigrationEventType.MIGRATION_STARTED).build());
        publisher.publish(completeBuilder(MigrationEventType.MIGRATION_SUCCEEDED).build());
        publisher.publish(completeBuilder(MigrationEventType.COMMAND_FINISHED).build());

        assertEquals(4, first.events.size());
        assertEquals(first.events, second.events, "listeners see the same sequence");
        assertEquals(Arrays.asList(MigrationEventType.COMMAND_STARTED, MigrationEventType.MIGRATION_STARTED,
                MigrationEventType.MIGRATION_SUCCEEDED, MigrationEventType.COMMAND_FINISHED),
                first.eventTypes(), "the delivered sequence equals the published sequence");
    }

    /** Any listener Throwable is swallowed with a degraded audit record; delivery continues. */
    @Test
    void testListenerThrowableIsSwallowedAndRecorded() {
        registry.addListener(new FailingListener(new RuntimeException("listener boom")));
        RecordingListener after = new RecordingListener("after");
        registry.addListener(after);

        assertDoesNotThrow(() -> publisher.publish(
                completeBuilder(MigrationEventType.MIGRATION_SUCCEEDED).build()));
        assertEquals(1, after.events.size(), "delivery continues after a failing listener");

        assertDoesNotThrow(() -> publisher.publish(
                completeBuilder(MigrationEventType.MIGRATION_FAILED).build()));
        assertEquals(2, after.events.size(), "delivery continues after a listener Error too");

        String degraded = appender.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .filter(message -> message.contains("nop.db.migration.event-listener-degraded"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no degraded audit record: " + appender.list));
        assertTrue(degraded.contains(FailingListener.class.getName()),
                "the degraded record identifies the listener: " + degraded);
        assertFalse(degraded.contains("listener boom"),
                "the degraded record never carries exception message data values: " + degraded);
    }

    /** A listener throwing an Error is also caught: the migration result can never change. */
    @Test
    void testListenerErrorIsAlsoSwallowed() {
        registry.addListener(new FailingListener(new AssertionError("listener error")));
        RecordingListener after = new RecordingListener("after");
        registry.addListener(after);

        assertDoesNotThrow(() -> publisher.publish(
                completeBuilder(MigrationEventType.FAKE).build()));
        assertEquals(1, after.events.size());
    }

    /** With no listener registered the default SLF4J face logs the event (no silent skip). */
    @Test
    void testDefaultSlf4jFaceWhenNoListenerIsRegistered() {
        assertTrue(registry.isEmpty());
        MigrationEvent event = completeBuilder(MigrationEventType.MIGRATION_SUCCEEDED)
                .durationMs(12L).build();
        publisher.publish(event);

        String line = appender.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .filter(message -> message.contains("nop.db.migration.event:"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("the default SLF4J face logged nothing"));
        assertTrue(line.contains("type=MIGRATION_SUCCEEDED"), line);
        assertTrue(line.contains("querySpace=default"), line);
        assertTrue(line.contains("version=1.0.0"), line);
        assertTrue(line.contains("durationMs=12"), line);
    }

    /** The registry add/remove face behaves as contracted. */
    @Test
    void testRegistryAddRemove() {
        assertThrows(IllegalArgumentException.class, () -> registry.addListener(null),
                "null listener is a typed rejection");

        RecordingListener listener = new RecordingListener("l");
        registry.addListener(listener);
        assertFalse(registry.isEmpty());
        assertEquals(1, registry.getListeners().size());
        assertSame(listener, registry.getListeners().get(0));

        registry.removeListener(listener);
        assertTrue(registry.isEmpty());
        registry.removeListener(listener); // removing an unknown listener is a no-op

        // the snapshot is immutable
        List<IMigrationEventListener> snapshot = registry.getListeners();
        registry.addListener(listener);
        assertEquals(0, snapshot.size(), "a snapshot never changes with later registration");
    }

    private static MigrationEvent.Builder completeBuilder(MigrationEventType type) {
        MigrationEvent.Builder builder = MigrationEvent.builder(type)
                .querySpace("default")
                .fromState("RUNNING")
                .toState("SUCCEEDED");
        if (type.isMigrationLevel() || type.isChangeLevel() || type.isAudit()) {
            builder.version("1.0.0");
        }
        if (type.isChangeLevel()) {
            builder.changeId("c0").changeType("createTable");
        }
        if (type.requiresErrorCode()) {
            builder.errorCode("ERR_DB_MIGRATION_TEST");
        }
        return builder;
    }

    private static final class RecordingListener implements IMigrationEventListener {
        private final String name;
        private final List<MigrationEvent> events = new ArrayList<>();

        RecordingListener(String name) {
            this.name = name;
        }

        @Override
        public void onMigrationEvent(MigrationEvent event) {
            events.add(event);
        }

        List<MigrationEventType> eventTypes() {
            List<MigrationEventType> types = new ArrayList<>();
            for (MigrationEvent event : events) {
                types.add(event.getType());
            }
            return types;
        }

        @Override
        public String toString() {
            return "RecordingListener[" + name + "]";
        }
    }

    private static final class FailingListener implements IMigrationEventListener {
        private final Throwable failure;

        FailingListener(Throwable failure) {
            this.failure = failure;
        }

        @Override
        public void onMigrationEvent(MigrationEvent event) {
            if (failure instanceof Error) {
                throw (Error) failure;
            }
            throw (RuntimeException) failure;
        }
    }
}
