package com.aether.minions.hook;

import com.aether.hook.permission.PermissionLimitResolver;
import com.aether.hook.permission.UnifiedPermissionService;
import com.aether.minions.config.MainConfig;
import com.aether.minions.config.PluginConfig;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Computes maximum minion placement quotas using shared {@link UnifiedPermissionService}
 * (or a local {@link PermissionLimitResolver} fallback in headless tests).
 */
public final class LimitService {

    private static final String BYPASS_PERMISSION = "aetherminions.bypass.limit";
    private static final String CACHE_NAMESPACE = "aetherminions:place";

    private final PluginConfig config;
    private final @Nullable UnifiedPermissionService sharedPermissions;
    private final @Nullable PermissionLimitResolver localResolver;
    private volatile long lastRevision = -1L;

    public LimitService(PluginConfig config) {
        this(config, null);
    }

    public LimitService(PluginConfig config, @Nullable UnifiedPermissionService sharedPermissions) {
        this.config = config;
        this.sharedPermissions = sharedPermissions;
        this.localResolver = sharedPermissions == null ? new PermissionLimitResolver(3_000L) : null;
    }

    public boolean hasPermission(Player player, String permission) {
        return sharedPermissions != null
            ? sharedPermissions.hasPermission(player, permission)
            : localResolver.hasPermission(player, permission);
    }

    public int maxPlaceable(Player player) {
        long rev = config.revision();
        if (rev != lastRevision) {
            invalidateAll();
            lastRevision = rev;
        }
        Map<String, Integer> groupLimits = new LinkedHashMap<>();
        for (MainConfig.LimitGroup group : config.main().placeLimits().groups()) {
            if (group.permission() != null && !group.permission().isBlank()) {
                groupLimits.merge(group.permission(), group.limit(), Math::max);
            }
        }
        int defaultLimit = Math.max(0, config.main().placeLimits().defaultLimit());
        int resolved = sharedPermissions != null
            ? sharedPermissions.resolveMaxLimit(
                player, CACHE_NAMESPACE, BYPASS_PERMISSION, "aetherminions.limit.", groupLimits, defaultLimit
            )
            : localResolver.resolveMaxLimit(
                player, CACHE_NAMESPACE, BYPASS_PERMISSION, "aetherminions.limit.", groupLimits, defaultLimit
            );
        return Math.max(0, resolved);
    }

    public int maxPerRegion(Player player) {
        if (hasPermission(player, BYPASS_PERMISSION)) {
            return Integer.MAX_VALUE;
        }
        int max = config.main().placeLimits().maxPerRegion();
        return max <= 0 ? Integer.MAX_VALUE : max;
    }

    public int maxPerChunk(Player player) {
        if (hasPermission(player, BYPASS_PERMISSION)) {
            return Integer.MAX_VALUE;
        }
        int max = config.main().placeLimits().maxPerChunk();
        return max <= 0 ? Integer.MAX_VALUE : max;
    }

    public int maxPerArea(Player player) {
        if (hasPermission(player, BYPASS_PERMISSION)) {
            return Integer.MAX_VALUE;
        }
        MainConfig.PlaceLimitSettings limits = config.main().placeLimits();
        if (limits.areaLimitRadiusChunks() <= 0 || limits.maxPerArea() <= 0) {
            return Integer.MAX_VALUE;
        }
        return limits.maxPerArea();
    }

    public void invalidate(@Nullable UUID playerId) {
        if (sharedPermissions != null) {
            if (playerId != null) sharedPermissions.invalidatePlayer(playerId);
        } else if (localResolver != null) {
            localResolver.invalidatePlayer(playerId);
        }
    }

    public void invalidateAll() {
        if (sharedPermissions != null) {
            sharedPermissions.limits().invalidateAll();
        } else if (localResolver != null) {
            localResolver.invalidateAll();
        }
    }
}
