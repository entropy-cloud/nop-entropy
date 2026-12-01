package io.nop.ib.junit;

import org.junit.jupiter.api.Test;

/**
 * Fork-log diagnostic probe (NOT a surefire test — the class name avoids the
 * *Test pattern, so nop-ib's own surefire run skips it; it is only dispatched
 * by {@link TestForkLogDump} through a real IbJUnitRunner fork). Always fails
 * with a marker message that the regression test greps for in the fork log.
 */
class ForkLogFailureProbe {

    @Test
    void alwaysFailsWithMarker() {
        throw new IllegalStateException("nop-ib-fork-log-probe intentional failure");
    }
}
