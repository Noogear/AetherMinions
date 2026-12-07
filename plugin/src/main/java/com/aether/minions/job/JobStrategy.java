package com.aether.minions.job;

import com.aether.minions.actor.MinionActor;
import com.aether.runtime.spatial.BlockPos;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.config.JobSpec;
import org.bukkit.inventory.ItemStack;

import java.util.List;

/**
 * Strategy contract for each minion worker archetype (Miner, Lumberjack, Farmer, Fisher, etc.).
 * Ticks run on the shard actor thread; only strategies mutating Bukkit world state bridge a short
 * closure through {@link com.aether.runtime.spatial.RegionWorkDispatcher}.
 */
public interface JobStrategy {

    record WorkOutcome(
        int workCount,
        List<ItemStack> drops,
        int expGained,
        List<BlockPos> effectPoints,
        boolean consumeHunger,
        @org.jetbrains.annotations.Nullable BlockPos focusPoint,
        boolean chestInvalidated,
        int preSoldCount,
        double preSoldGross,
        boolean dropsPreProcessed,
        List<ItemStack> preSaleItems
    ) {
        public static final WorkOutcome NOTHING = new WorkOutcome(0, List.of(), 0, List.of(), false);

        public WorkOutcome(int workCount, List<ItemStack> drops, int expGained, List<BlockPos> effectPoints,
                           boolean consumeHunger, @org.jetbrains.annotations.Nullable BlockPos focusPoint,
                           boolean chestInvalidated, int preSoldCount, double preSoldGross, boolean dropsPreProcessed) {
            this(workCount, drops, expGained, effectPoints, consumeHunger, focusPoint, chestInvalidated,
                    preSoldCount, preSoldGross, dropsPreProcessed, List.of());
        }

        public WorkOutcome(
            int workCount,
            List<ItemStack> drops,
            int expGained,
            List<BlockPos> effectPoints,
            boolean consumeHunger
        ) {
            this(
                workCount,
                drops,
                expGained,
                effectPoints,
                consumeHunger,
                effectPoints != null && !effectPoints.isEmpty() ? effectPoints.get(0) : null,
                false,
                0,
                0.0,
                false
            );
        }

        public static WorkOutcome processed(
            int workCount,
            RegionJobSupport.ProcessedDrops processed,
            int expGained,
            List<BlockPos> effectPoints,
            boolean consumeHunger
        ) {
            return processed(
                workCount,
                processed,
                expGained,
                effectPoints,
                consumeHunger,
                effectPoints != null && !effectPoints.isEmpty() ? effectPoints.get(0) : null
            );
        }

        public static WorkOutcome processed(
            int workCount,
            RegionJobSupport.ProcessedDrops processed,
            int expGained,
            List<BlockPos> effectPoints,
            boolean consumeHunger,
            @org.jetbrains.annotations.Nullable BlockPos focusPoint
        ) {
            return new WorkOutcome(
                workCount,
                processed.remainingDrops(),
                expGained,
                effectPoints,
                consumeHunger,
                focusPoint,
                processed.chestInvalidated(),
                processed.preSoldCount(),
                processed.preSoldGross(),
                true,
                processed.preSaleItems()
            );
        }
    }

    String id();

    default boolean requiresAvailableStorage() {
        return true;
    }

    default boolean allowsIdleHeadLook() {
        return true;
    }

    void executeAsyncTick(
        MinionActor actor,
        JobSpec job,
        JobSpec.JobLevelSpec level,
        MinionSnapshot snapshot,
        JobServices services
    );
}
