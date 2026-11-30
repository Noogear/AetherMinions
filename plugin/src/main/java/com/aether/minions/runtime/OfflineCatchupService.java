package com.aether.minions.runtime;

import com.aether.minions.actor.MinionActor;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.config.JobSpec;
import com.aether.minions.config.MainConfig;
import com.aether.minions.config.PluginConfig;
import com.aether.minions.job.ToolSupport;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Offline / unloaded-chunk catch-up simulator. Computes bounded simulated production
 * without force-loading chunks, strictly capped by:
 * <ol>
 *   <li>Configured {@code maxHours} and {@code efficiencyMultiplier}</li>
 *   <li>Minion remaining hunger (when hunger is enabled)</li>
 *   <li>Available internal storage capacity</li>
 *   <li>Equipped custom tool remaining durability (when durability consumption is enabled)</li>
 * </ol>
 */
public final class OfflineCatchupService {

    public record CatchupCalculation(
        int cycles,
        int hungerConsumed,
        List<ItemStack> producedDrops,
        int expGained
    ) {
        public static final CatchupCalculation NONE = new CatchupCalculation(0, 0, List.of(), 0);
    }

    private OfflineCatchupService() {
    }

    /**
     * Pure deterministic calculation of offline catch-up production for one minion.
     */
    public static CatchupCalculation calculate(
        MinionSnapshot snap,
        @Nullable JobSpec job,
        MainConfig main,
        long nowMillis
    ) {
        MainConfig.OfflineCatchupSettings cfg = main.gameplay().offlineCatchup();
        if (!cfg.enabled() || job == null || !snap.settings().working()) {
            return CatchupCalculation.NONE;
        }
        long lastWork = snap.lastWorkAt();
        if (lastWork <= 0L || nowMillis <= lastWork) {
            return CatchupCalculation.NONE;
        }
        String strategy = job.strategy().toLowerCase(Locale.ROOT);
        // Only resource-producing jobs simulate offline drops; support/utility jobs skip.
        Material producedMat = offlineSampleMaterial(strategy, job);
        if (producedMat == null || producedMat == Material.AIR) {
            return CatchupCalculation.NONE;
        }

        JobSpec.JobLevelSpec lv = job.levelConfig(snap.level());
        long maxElapsedMs = cfg.maxHours() * 3_600_000L;
        long elapsedMs = Math.min(nowMillis - lastWork, maxElapsedMs);
        long intervalMs = Math.max(200L, lv.actionIntervalTicks() * 50L);
        if (elapsedMs < intervalMs * 2L) {
            return CatchupCalculation.NONE;
        }

        int rawCycles = (int) Math.min(100_000L, Math.floor((elapsedMs / (double) intervalMs) * cfg.efficiencyMultiplier()));
        if (rawCycles <= 0) {
            return CatchupCalculation.NONE;
        }

        // Cap 1: hunger
        int cappedCycles = rawCycles;
        boolean consumeHunger = cfg.consumeHunger() && !main.gameplay().disableHunger();
        if (consumeHunger) {
            if (snap.hunger() <= 0) {
                return CatchupCalculation.NONE;
            }
            cappedCycles = Math.min(cappedCycles, snap.hunger());
        }

        // Cap 2: available storage space
        int freeSpace = snap.freeStorageSpace();
        if (freeSpace <= 0) {
            return CatchupCalculation.NONE;
        }
        cappedCycles = Math.min(cappedCycles, freeSpace);

        // Cap 3: custom tool remaining durability
        MainConfig.ToolSettings toolCfg = main.gameplay().tools();
        if (toolCfg.enabled() && toolCfg.consumeDurability() && snap.hasCustomTool() && ToolSupport.supportsTool(strategy)) {
            ItemStack tool = ToolSupport.deserializeTool(snap.customToolBytes());
            int remDur = ToolSupport.remainingDurability(tool);
            if (remDur != Integer.MAX_VALUE) {
                int usable = toolCfg.preventBreak() ? Math.max(0, remDur - 1) : remDur;
                cappedCycles = Math.min(cappedCycles, usable);
            }
        }

        if (cappedCycles <= 0) {
            return CatchupCalculation.NONE;
        }

        List<ItemStack> drops = splitMaterial(producedMat, cappedCycles);
        int expPerCycle = job.expFor(producedMat.name());
        int totalExp = (int) Math.min(Integer.MAX_VALUE, Math.round(cappedCycles * expPerCycle * (lv.dropExpChance() / 100.0)));
        return new CatchupCalculation(cappedCycles, consumeHunger ? cappedCycles : 0, drops, Math.max(0, totalExp));
    }

    /** Executes catch-up on the actor's shard thread and returns total items produced. */
    public static int runForActor(MinionActor actor, PluginConfig config, long nowMillis) {
        MinionSnapshot snap = actor.snapshot();
        JobSpec job = config.job(snap.jobId());
        CatchupCalculation calc = calculate(snap, job, config.main(), nowMillis);
        if (calc.cycles() <= 0) {
            actor.touchLastWorkAt(nowMillis);
            return 0;
        }
        return actor.applyOfflineCatchup(
            calc.cycles(),
            calc.hungerConsumed(),
            calc.producedDrops(),
            calc.expGained(),
            0.0,
            0
        );
    }

    private static @Nullable Material offlineSampleMaterial(String strategy, JobSpec job) {
        return switch (strategy) {
            case "miner", "generator" -> firstValidBlockMaterial(job, Material.COBBLESTONE);
            case "lumberjack" -> firstValidBlockMaterial(job, Material.OAK_LOG);
            case "farmer" -> Material.WHEAT;
            case "fisher" -> Material.COD;
            case "slayer" -> Material.ROTTEN_FLESH;
            default -> null;
        };
    }

    private static Material firstValidBlockMaterial(JobSpec job, Material fallback) {
        for (String target : job.filterTargets()) {
            Material m = Material.matchMaterial(target);
            if (m != null && m != Material.AIR && m != Material.CAVE_AIR && m != Material.VOID_AIR) {
                return m;
            }
        }
        return fallback;
    }

    private static List<ItemStack> splitMaterial(Material mat, int total) {
        if (org.bukkit.Bukkit.getServer() == null) {
            return List.of();
        }
        int maxStack = Math.max(1, mat.getMaxStackSize());
        List<ItemStack> out = new ArrayList<>((total / maxStack) + 1);
        int rem = total;
        while (rem > 0) {
            int take = Math.min(rem, maxStack);
            out.add(new ItemStack(mat, take));
            rem -= take;
        }
        return out;
    }
}
