package com.aether.minions.api.port;

import org.bukkit.Location;
import org.jetbrains.annotations.Nullable;

/**
 * SPI resolving a location into a stable island/claim identity for shared per-region minion quotas.
 */
public interface RegionQuotaProvider {

    record RegionIdentity(String providerName, String regionId) {
        public String compositeKey() {
            return providerName + ":" + regionId;
        }
    }

    /** Returns the owning region/island identity at {@code location}, or {@code null} if wilderness. */
    @Nullable RegionIdentity resolveRegion(Location location);
}
