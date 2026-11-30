package com.aether.minions.api;

import com.aether.minions.api.port.MinionService;
import org.jetbrains.annotations.Nullable;

/**
 * Static entry point for external plugins interacting with AetherMinions.
 */
public final class AetherMinionsAPI {

    private static volatile @Nullable MinionService service;

    private AetherMinionsAPI() {
    }

    public static void setService(@Nullable MinionService instance) {
        service = instance;
    }

    public static MinionService getService() {
        MinionService current = service;
        if (current == null) {
            throw new IllegalStateException("AetherMinionsAPI service is not initialized");
        }
        return current;
    }

    public static boolean isAvailable() {
        return service != null;
    }
}
