/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.log.logback;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.encoder.PatternLayoutEncoder;
import ch.qos.logback.classic.joran.JoranConfigurator;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import ch.qos.logback.core.ConsoleAppender;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.slf4j.LoggerFactory;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The shipped default logback template must render traceId/spanId/requestId from MDC
 * on a real worker thread, not only contain the tokens in static text.
 */
class TestDefaultPatternWorkerTraceLog {
    static final class CapturingAppender extends AppenderBase<ILoggingEvent> {
        final PatternLayoutEncoder encoder;
        final StringBuilder output = new StringBuilder();

        CapturingAppender(PatternLayoutEncoder encoder) {
            this.encoder = encoder;
        }

        @Override
        protected void append(ILoggingEvent event) {
            output.append(encoder.getLayout().doLayout(event));
        }
    }

    @Test
    void workerLogUsesDefaultPatternTraceAndRequestKeys() throws Exception {
        LoggerContext templateContext = new LoggerContext();
        JoranConfigurator configurator = new JoranConfigurator();
        configurator.setContext(templateContext);
        configurator.doConfigure("src/main/resources/logback.xml");

        Logger root = templateContext.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        ConsoleAppender<ILoggingEvent> console = (ConsoleAppender<ILoggingEvent>) root.getAppender("CONSOLE");
        String pattern = ((PatternLayoutEncoder) console.getEncoder()).getPattern();

        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        PatternLayoutEncoder encoder = new PatternLayoutEncoder();
        encoder.setContext(context);
        encoder.setPattern(pattern);
        encoder.start();
        CapturingAppender capture = new CapturingAppender(encoder);
        capture.setContext(context);
        capture.start();

        Logger logger = context.getLogger("io.nop.default-pattern.worker." + System.nanoTime());
        logger.setLevel(Level.INFO);
        logger.setAdditive(false);
        logger.addAppender(capture);

        Thread worker = new Thread(() -> {
            MDC.put("traceId", "trace-worker");
            MDC.put("spanId", "span-worker");
            MDC.put("requestId", "req-worker");
            try {
                logger.info("worker-line");
            } finally {
                MDC.clear();
            }
        }, "trace-worker-test");
        worker.start();
        worker.join(5_000);
        logger.detachAppender(capture);
        capture.stop();
        encoder.stop();

        String rendered = capture.output.toString();
        assertTrue(!rendered.isEmpty(), "worker log event must be captured");
        assertTrue(rendered.contains("trace-worker/span-worker/req-worker"), rendered);
    }
}
