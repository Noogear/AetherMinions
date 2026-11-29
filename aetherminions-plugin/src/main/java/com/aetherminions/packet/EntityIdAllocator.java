package com.aetherminions.packet;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Lock-free high-range virtual entity ID allocator avoiding collisions with server entity IDs.
 */
public final class EntityIdAllocator {

    private static final int MIN_ENTITY_ID = 1_500_000_000;
    // Keep strictly below AetherChests' fallback base (2_000_000_000) so virtual entity IDs never collide.
    private static final int MAX_ENTITY_ID = 1_900_000_000;

    private final AtomicInteger counter = new AtomicInteger(MIN_ENTITY_ID);

    public int nextEntityId() {
        return counter.getAndUpdate(current -> current >= MAX_ENTITY_ID ? MIN_ENTITY_ID : current + 1);
    }
}
