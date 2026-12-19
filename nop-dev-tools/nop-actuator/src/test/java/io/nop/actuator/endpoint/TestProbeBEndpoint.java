/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.endpoint;

import io.nop.actuator.model.NopActuatorContent;
import io.nop.actuator.support.ActuatorRuntime;
import io.nop.api.core.annotations.biz.BizModel;
import io.nop.api.core.annotations.biz.BizQuery;
import io.nop.api.core.annotations.directive.Auth;
import io.nop.core.context.IServiceContext;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static io.nop.actuator.ActuatorConstants.BIZ_MODEL_NAME;

/**
 * Test-scope probe endpoint B. It is not a production endpoint: it exists only to prove that disabling one
 * endpoint removes exactly that operation.
 */
@BizModel(BIZ_MODEL_NAME)
public class TestProbeBEndpoint extends AbstractNopActuatorEndpoint {
    private final AtomicInteger callCount = new AtomicInteger();

    public TestProbeBEndpoint(ActuatorRuntime runtime) {
        super(runtime, "testProbeB");
    }

    public int getCallCount() {
        return callCount.get();
    }

    @BizQuery
    @Auth(roles = "admin,nop-admin")
    public TestProbeResult testProbeB(IServiceContext context) {
        return execute(context, null, (budget, meta) -> {
            callCount.incrementAndGet();

            String text = budget.consumeText("probe-b-content");
            TestProbeResult result = new TestProbeResult();
            result.setMeta(meta);
            result.setItems(new ArrayList<>());

            NopActuatorContent content = new NopActuatorContent();
            content.setView("text");
            content.setFormat("text/plain");
            content.setText(text);
            content.setBytes(text.getBytes(StandardCharsets.UTF_8).length);
            content.setTruncated(budget.isTruncated());
            content.setRedactionMode("none");
            result.setContent(content);
            return result;
        });
    }
}
