package com.aether.minions.hook;

import com.aether.minions.api.port.RegionQuotaProvider;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.plugin.PluginManager;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Method;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Zero-hard-dependency reflection bridge resolving stable island/claim identities across
 * SuperiorSkyblock2, BentoBox, Dominion, Lands, Residence, PlotSquared, and WorldGuard.
 */
public final class RegionQuotaBridge implements RegionQuotaProvider {

    private final Supplier<List<String>> prioritySupplier;

    public RegionQuotaBridge() {
        this(() -> com.aether.minions.config.MainConfig.HooksSettings.DEFAULT_REGION_PRIORITY);
    }

    public RegionQuotaBridge(Supplier<List<String>> prioritySupplier) {
        this.prioritySupplier = prioritySupplier != null
            ? prioritySupplier
            : () -> com.aether.minions.config.MainConfig.HooksSettings.DEFAULT_REGION_PRIORITY;
    }

    @Override
    public @Nullable RegionIdentity resolveRegion(@Nullable Location loc) {
        if (loc == null || loc.getWorld() == null || Bukkit.getServer() == null) {
            return null;
        }
        PluginManager pm = Bukkit.getPluginManager();
        List<String> priority = prioritySupplier.get();
        if (priority == null || priority.isEmpty()) {
            return null;
        }
        for (String provider : priority) {
            if (provider == null || provider.isBlank()) {
                continue;
            }
            RegionIdentity id = switch (provider.trim().toLowerCase(Locale.ROOT)) {
                case "superiorskyblock2" -> pm.isPluginEnabled("SuperiorSkyblock2") ? trySuperiorSkyblock(loc) : null;
                case "bentobox" -> pm.isPluginEnabled("BentoBox") ? tryBentoBox(loc) : null;
                case "dominion" -> pm.isPluginEnabled("Dominion") ? tryDominion(loc) : null;
                case "residence" -> pm.isPluginEnabled("Residence") ? tryResidence(loc) : null;
                case "lands" -> pm.isPluginEnabled("Lands") ? tryLands(loc) : null;
                case "plotsquared" -> pm.isPluginEnabled("PlotSquared") ? tryPlotSquared(loc) : null;
                case "worldguard" -> pm.isPluginEnabled("WorldGuard") ? tryWorldGuard(loc) : null;
                default -> null;
            };
            if (id != null) {
                return id;
            }
        }
        return null;
    }

    private static @Nullable RegionIdentity trySuperiorSkyblock(Location loc) {
        try {
            Class<?> api = Class.forName("com.bgsoftware.superiorskyblock.api.SuperiorSkyblockAPI");
            Object island = api.getMethod("getIslandAt", Location.class).invoke(null, loc);
            if (island == null) return null;
            Object uuid = island.getClass().getMethod("getUniqueId").invoke(island);
            return uuid != null ? new RegionIdentity("SuperiorSkyblock2", uuid.toString()) : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static @Nullable RegionIdentity tryBentoBox(Location loc) {
        try {
            Class<?> bb = Class.forName("world.bentobox.bentobox.BentoBox");
            Object instance = bb.getMethod("getInstance").invoke(null);
            if (instance == null) return null;
            Object islands = instance.getClass().getMethod("getIslands").invoke(instance);
            Object opt = islands.getClass().getMethod("getIslandAt", Location.class).invoke(islands, loc);
            if (opt instanceof Optional<?> o && o.isPresent()) {
                Object island = o.get();
                Object uniqueId = island.getClass().getMethod("getUniqueId").invoke(island);
                return uniqueId != null ? new RegionIdentity("BentoBox", uniqueId.toString()) : null;
            }
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static @Nullable RegionIdentity tryDominion(Location loc) {
        try {
            Class<?> apiCls = Class.forName("cn.lunadeer.dominion.api.DominionAPI");
            Object api = apiCls.getMethod("getInstance").invoke(null);
            if (api == null) return null;
            Object dom = api.getClass().getMethod("getDominion", Location.class).invoke(api, loc);
            if (dom == null) return null;
            Object id = dom.getClass().getMethod("getId").invoke(dom);
            return id != null ? new RegionIdentity("Dominion", id.toString()) : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static @Nullable RegionIdentity tryResidence(Location loc) {
        try {
            Class<?> resCls = Class.forName("com.bekvon.bukkit.residence.Residence");
            Object instance = resCls.getMethod("getInstance").invoke(null);
            if (instance == null) return null;
            Object mgr = instance.getClass().getMethod("getResidenceManager").invoke(instance);
            Object claimed = mgr.getClass().getMethod("getByLoc", Location.class).invoke(mgr, loc);
            if (claimed == null) return null;
            Object name = claimed.getClass().getMethod("getName").invoke(claimed);
            return name != null ? new RegionIdentity("Residence", name.toString()) : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static @Nullable RegionIdentity tryLands(Location loc) {
        try {
            Class<?> apiCls = Class.forName("me.angeschossen.lands.api.LandsIntegration");
            Method ofMethod = apiCls.getMethod("of", org.bukkit.plugin.Plugin.class);
            var plugin = Bukkit.getPluginManager().getPlugin("AetherMinions");
            if (plugin == null) return null;
            Object api = ofMethod.invoke(null, plugin);
            Object area = api.getClass().getMethod("getArea", Location.class).invoke(api, loc);
            if (area == null) return null;
            Object land = area.getClass().getMethod("getLand").invoke(area);
            if (land == null) return null;
            Object id = land.getClass().getMethod("getId").invoke(land);
            return id != null ? new RegionIdentity("Lands", id.toString()) : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static @Nullable RegionIdentity tryPlotSquared(Location loc) {
        try {
            Class<?> locCls = Class.forName("com.plotsquared.core.location.Location");
            Object psLoc = locCls.getMethod("at", String.class, int.class, int.class, int.class)
                .invoke(null, loc.getWorld().getName(), loc.getBlockX(), loc.getBlockY(), loc.getBlockZ());
            Object plot = psLoc.getClass().getMethod("getOwnedPlot").invoke(psLoc);
            if (plot == null) return null;
            Object id = plot.getClass().getMethod("getId").invoke(plot);
            return id != null ? new RegionIdentity("PlotSquared", loc.getWorld().getName() + ":" + id) : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static @Nullable RegionIdentity tryWorldGuard(Location loc) {
        try {
            Class<?> wgCls = Class.forName("com.sk89q.worldguard.WorldGuard");
            Object wg = wgCls.getMethod("getInstance").invoke(null);
            Object platform = wg.getClass().getMethod("getPlatform").invoke(wg);
            Object container = platform.getClass().getMethod("getRegionContainer").invoke(platform);
            Object query = container.getClass().getMethod("createQuery").invoke(container);
            Class<?> adapterCls = Class.forName("com.sk89q.worldedit.bukkit.BukkitAdapter");
            Object weLoc = adapterCls.getMethod("adapt", Location.class).invoke(null, loc);
            Object set = query.getClass().getMethod("getApplicableRegions", weLoc.getClass()).invoke(query, weLoc);
            Object regions = set.getClass().getMethod("getRegions").invoke(set);
            if (regions instanceof Collection<?> col && !col.isEmpty()) {
                Object best = null;
                int bestPriority = Integer.MIN_VALUE;
                for (Object r : col) {
                    int pri = (int) r.getClass().getMethod("getPriority").invoke(r);
                    if (best == null || pri > bestPriority) {
                        best = r;
                        bestPriority = pri;
                    }
                }
                if (best != null) {
                    Object id = best.getClass().getMethod("getId").invoke(best);
                    return id != null ? new RegionIdentity("WorldGuard", loc.getWorld().getName() + ":" + id) : null;
                }
            }
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
