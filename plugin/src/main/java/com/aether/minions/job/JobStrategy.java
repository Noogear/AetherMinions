package com.aether.minions.job;

import com.aether.config.view.ConfigSection;
import com.aether.minions.actor.MinionActor;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.config.JobBehaviorSpec;
import com.aether.minions.config.JobSpec;
import com.aether.registry.SchemaDescriptor;
import com.aether.runtime.spatial.BlockPos;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;

/**
 * Strategy contract for each minion worker archetype (Miner, Lumberjack, Farmer, Fisher, etc.).
 * Ticks run on the shard actor thread; only strategies mutating Bukkit world state bridge a short
 * closure through {@link com.aether.runtime.spatial.RegionWorkDispatcher}.
 */
public interface JobStrategy extends SchemaDescriptor.Described {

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

    default List<String> aliases() {
        return List.of();
    }

    default String defaultAnimationId() {
        return "swing";
    }

    default JobBehaviorSpec defaultBehavior() {
        return JobBehaviorSpec.GenericBehavior.DEFAULT;
    }

    default JobBehaviorSpec parseBehavior(@Nullable ConfigSection sec) {
        return JobBehaviorSpec.parseGeneric(sec);
    }

    default @Nullable Material offlineSampleMaterial(JobSpec job) {
        return null;
    }

    default boolean hasOfflineCatchup(JobSpec job) {
        Material m = offlineSampleMaterial(job);
        return m != null && m != Material.AIR;
    }

    default Map<Material, Integer> rollOfflineCatchup(JobSpec job, int cycles) {
        Material m = offlineSampleMaterial(job);
        return (cycles <= 0 || m == null || m == Material.AIR) ? Map.of() : Map.of(m, cycles);
    }

    default List<SchemaDescriptor.FieldDescriptor> behaviorFields() {
        return List.of();
    }

    @Override
    default SchemaDescriptor schema() {
        var builder = SchemaDescriptor.builder(id())
                .aliases(aliases())
                .category("minion_job")
                .owner("aetherminions")
                .field(SchemaDescriptor.FieldDescriptor.of("offline-sample-material", SchemaDescriptor.ParamKind.MATERIAL, false))
                .fields(behaviorFields())
                .meta("defaultAnimation", defaultAnimationId())
                .meta("requiresAvailableStorage", requiresAvailableStorage())
                .meta("allowsIdleHeadLook", allowsIdleHeadLook());
        return builder.build();
    }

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
