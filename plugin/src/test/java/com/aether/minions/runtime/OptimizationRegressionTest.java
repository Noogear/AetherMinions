package com.aether.minions.runtime;

import com.aether.runtime.loop.TickWheel;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class OptimizationRegressionTest {

    @Test
    void sharedAetherLibTickWheelSupportsLookaheadAndMultiRoundAdvance() {
        TickWheel wheel = new TickWheel();
        assertEquals(Long.MAX_VALUE, wheel.ticksUntilNextDue());
        assertEquals(0, wheel.size());

        AtomicInteger hits = new AtomicInteger();
        wheel.schedule(hits::incrementAndGet, 300L);
        assertEquals(1, wheel.size());
        assertEquals(300L, wheel.ticksUntilNextDue());

        wheel.advanceBy(100L, Throwable::printStackTrace);
        assertEquals(0, hits.get());
        assertEquals(200L, wheel.ticksUntilNextDue());

        wheel.advanceBy(200L, Throwable::printStackTrace);
        assertEquals(1, hits.get());
        assertTrue(wheel.isEmpty());
    }
}
