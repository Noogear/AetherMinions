package com.aether.minions.api;

import com.aether.runtime.hub.AetherServices;

import com.aether.minions.api.port.MinionService;

/**
 * Static entry point for external plugins interacting with AetherMinions.
 */
public final class AetherMinionsAPI {

    private AetherMinionsAPI() {
    }

    public static MinionService getService() {
        MinionService current = AetherServices.find(MinionService.class);
        if (current == null) {
            throw new IllegalStateException("AetherMinionsAPI service is not initialized");
        }
        return current;
    }

    public static boolean isAvailable() {
        return AetherServices.find(MinionService.class) != null;
    }
}
