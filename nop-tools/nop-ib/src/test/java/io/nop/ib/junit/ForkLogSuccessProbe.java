package io.nop.ib.junit;

import org.junit.jupiter.api.Test;

/**
 * Green counterpart of {@link ForkLogFailureProbe}: dispatched only by
 * {@link TestForkLogDump} through a real fork to prove a successful fork does
 * NOT produce a fork log (no growth on green runs).
 */
class ForkLogSuccessProbe {

    @Test
    void alwaysPasses() {
        // deliberately green
    }
}
