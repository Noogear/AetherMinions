package com.aether.minions.hook;

import com.aether.hook.permission.LuckPermsBridge;
import com.aether.hook.permission.PermissionLimitResolver;
import com.aether.minions.config.MainConfig;
import com.aether.minions.config.PluginConfig;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Computes maximum minion placement quotas using {@link PermissionLimitResolver} and {@link LuckPermsBridge}.
 */
public final class LimitService {

    private static final String BYPASS_PERMISSION = "aetherminions.bypass.limit";

    private final PluginConfig config;
    private final PermissionLimitResolver resolver;
    private volatile long lastRevision = -1L;

    public LimitService(PluginConfig config, @Nullable LuckPermsBridge luckPerms) {
        this.config = config;
        this.resolver = new PermissionLimitResolver(luckPerms, 3_000L);
    }

    public void attachLuckPerms(@Nullable LuckPermsBridge luckPerms) {
        this.resolver.attachLuckPerms(luckPerms);
    }

    public boolean hasPermission(Player player, String permission) {
        if (permission == null || permission.isBlank()) {
            return true;
        }
        if (config.main().performance().useLuckpermsCache()) {
            return resolver.hasPermission(player, permission);
        }
        return player.hasPermission(permission);
    }

    public int maxPlaceable(Player player) {
        long rev = config.revision();
        if (rev != lastRevision) {
            resolver.invalidateAll();
            lastRevision = rev;
        }
        Map<String, Integer> groupLimits = new LinkedHashMap<>();
        for (MainConfig.LimitGroup group : config.main().placeLimits().groups()) {
            if (group.permission() != null && !group.permission().isBlank()) {
                groupLimits.merge(group.permission(), group.limit(), Math::max);
            }
        }
        int defaultLimit = Math.max(0, config.main().placeLimits().defaultLimit());
        int resolved = resolver.resolveMaxLimit(
            player,
            "minions.place",
            BYPASS_PERMISSION,
            "aetherminions.limit.",
            groupLimits,
            defaultLimit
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

    public void invalidate(@Nullable UUID playerId) {
        resolver.invalidatePlayer(playerId);
    }

    public void invalidateAll() {
        resolver.invalidateAll();
    }
}
