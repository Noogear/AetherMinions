package com.aether.minions.runtime;

import com.aether.loop.GroupBackoffScheduler;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class OptimizationRegressionTest {

    @Test
    void sharedAetherLibBackoffSchedulerSupportsMultiStepAdvanceAndCancellation() {
        GroupBackoffScheduler<String, String, Integer> scheduler = new GroupBackoffScheduler<>();
        assertEquals(0, scheduler.pendingCount());

        AtomicInteger hits = new AtomicInteger();
        scheduler.schedule("k1", "g1", 300L, 1, (_, _) -> hits.incrementAndGet());
        scheduler.schedule("k2", "g1", 10L, 2, (_, _) -> hits.incrementAndGet());
        scheduler.cancel("k2");
        assertEquals(1, scheduler.pendingCount());

        for (int i = 0; i < 299; i++) {
            scheduler.advanceOneTick(Throwable::printStackTrace);
        }
        assertEquals(0, hits.get());
        scheduler.advanceOneTick(Throwable::printStackTrace);
        assertEquals(1, hits.get());
        assertEquals(0, scheduler.pendingCount());
    }
}
