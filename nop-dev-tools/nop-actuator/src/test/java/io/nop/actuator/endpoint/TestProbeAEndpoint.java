/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.endpoint;

import io.nop.actuator.model.NopActuatorContent;
import io.nop.actuator.support.ActuatorRuntime;
import io.nop.actuator.support.OutputBudget;
import io.nop.api.core.annotations.biz.BizModel;
import io.nop.api.core.annotations.biz.BizQuery;
import io.nop.api.core.annotations.core.Name;
import io.nop.api.core.annotations.core.Optional;
import io.nop.api.core.annotations.directive.Auth;
import io.nop.core.context.IServiceContext;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static io.nop.actuator.ActuatorConstants.BIZ_MODEL_NAME;

/**
 * Test-scope probe endpoint A. It is not a production endpoint: it exists only to exercise the gating matrix,
 * guard chain, rate limit, budget and envelope end to end.
 */
@BizModel(BIZ_MODEL_NAME)
public class TestProbeAEndpoint extends AbstractNopActuatorEndpoint {
    private final AtomicInteger callCount = new AtomicInteger();

    public TestProbeAEndpoint(ActuatorRuntime runtime) {
        super(runtime, "testProbeA");
    }

    public int getCallCount() {
        return callCount.get();
    }

    public void resetCallCount() {
        callCount.set(0);
    }

    @BizQuery
    @Auth(roles = "admin,nop-admin")
    public TestProbeResult testProbeA(@Name("maxBytes") @Optional Integer maxBytes,
                                      @Name("itemCount") @Optional Integer itemCount,
                                      IServiceContext context) {
        return execute(context, maxBytes, (budget, meta) -> {
            callCount.incrementAndGet();

            List<String> items = new ArrayList<>();
            int count = itemCount == null ? 3 : itemCount;
            for (int i = 0; i < count; i++) {
                String item = budget.consumeText("item-" + i + "-0123456789");
                if (item.isEmpty())
                    break;
                items.add(item);
            }

            String text = budget.consumeText("probe-content");
            TestProbeResult result = new TestProbeResult();
            result.setMeta(meta);
            result.setItems(items);
            result.setContent(content(text, budget));
            return result;
        });
    }

    private NopActuatorContent content(String text, OutputBudget budget) {
        NopActuatorContent content = new NopActuatorContent();
        content.setView("text");
        content.setFormat("text/plain");
        content.setText(text);
        content.setBytes(text.getBytes(StandardCharsets.UTF_8).length);
        content.setTruncated(budget.isTruncated());
        content.setRedactionMode("none");
        return content;
    }
}
