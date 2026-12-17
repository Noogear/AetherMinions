package com.aether.minions.job;

import com.aether.hook.stacker.RoseStackerBridge;
import com.aether.minions.actor.MinionActor;
import com.aether.item.InventoryDrops;
import com.aether.runtime.spatial.BlockPos;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.config.JobBehaviorSpec;
import com.aether.minions.config.JobSpec;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Collector strategy: vacuums nearby ground {@link Item} entities inside the minion's radius
 * (ignoring items tagged with {@link RegionJobSupport#NOT_COLLECT_KEY}) into chest/storage.
 */
public final class CollectorJob implements JobStrategy {

    @Override
    public String id() {
        return "collector";
    }

    @Override
    public String defaultAnimationId() {
        return "inspect";
    }

    @Override
    public com.aether.minions.config.JobBehaviorSpec defaultBehavior() {
        return com.aether.minions.config.JobBehaviorSpec.CollectorBehavior.DEFAULT;
    }

    @Override
    public com.aether.minions.config.JobBehaviorSpec parseBehavior(@org.jetbrains.annotations.Nullable com.aether.config.view.ConfigSection sec) {
        return sec == null || sec.isEmpty() ? defaultBehavior() : com.aether.minions.config.JobBehaviorSpec.parseCollector(sec);
    }

    @Override
    public java.util.List<com.aether.registry.SchemaDescriptor.FieldDescriptor> behaviorFields() {
        return java.util.List.of(
                com.aether.registry.SchemaDescriptor.FieldDescriptor.integer("max-items-per-cycle", false, 576, 1.0, 4096.0),
                com.aether.registry.SchemaDescriptor.FieldDescriptor.integer("overflow-cooldown-ms", false, 10000, 0.0, null)
        );
    }

    @Override
    public void executeAsyncTick(
        MinionActor actor,
        JobSpec job,
        JobSpec.JobLevelSpec level,
        MinionSnapshot snapshot,
        JobServices services
    ) {
        var dispatcher = services.regionDispatcher();
        if (dispatcher == null || !actor.tryBeginRegionJob()) {
            return;
        }
        boolean submitted = dispatcher.submitChunkTask(snapshot.position(), () -> {
            try {
                runRegionStep(actor, job, level, snapshot, services);
            } finally {
                actor.finishRegionJob();
            }
        });
        if (!submitted) {
            actor.finishRegionJob();
        }
    }

    private static void runRegionStep(
        MinionActor actor,
        JobSpec job,
        JobSpec.JobLevelSpec level,
        MinionSnapshot snapshot,
        JobServices services
    ) {
        BlockPos origin = snapshot.position();
        World world = RegionJobSupport.resolveLoadedWorld(origin);
        if (world == null) {
            return;
        }

        JobBehaviorSpec.CollectorBehavior behavior = job.behaviorAs(
            JobBehaviorSpec.CollectorBehavior.class, JobBehaviorSpec.CollectorBehavior.DEFAULT);
        double range = level.range() + UpgradeModuleService.extraRange(snapshot);
        boolean unlimitedOrDrop = snapshot.linkedChest() != null
            || level.autoSell()
            || UpgradeModuleService.hasAutoSell(snapshot)
            || !snapshot.settings().storageEnabled()
            || services.config().main().gameplay().overflowPolicy() == com.aether.minions.config.MainConfig.OverflowPolicy.DROP;
        int capacity = unlimitedOrDrop
            ? behavior.maxItemsPerCycle()
            : Math.min(behavior.maxItemsPerCycle(), Math.max(0, snapshot.maxStorageItems() - snapshot.totalStoredItems()));
        if (capacity <= 0) {
            return;
        }

        boolean useRoseStacker = services.config().main().hooks().roseStackerEnabled();
        List<Item> candidates = new ArrayList<>();
        for (Entity entity : world.getNearbyEntities(origin.toCenterLocation(), range, range, range)) {
            if (!(entity instanceof Item item) || !item.isValid() || item.isDead()) {
                continue;
            }
            if (RegionJobSupport.isNotCollectible(item)) {
                continue;
            }
            int maxPickupDelay = services.config().main().gameplay().maxPickupDelay();
            if (item.getPickupDelay() >= maxPickupDelay) {
                continue;
            }
            ItemStack stack = item.getItemStack();
            int itemAmt = useRoseStacker ? RoseStackerBridge.getItemAmount(item) : stack.getAmount();
            if (stack.getType() == Material.AIR || itemAmt <= 0) {
                continue;
            }
            if (!job.isTargetAllowed(stack.getType().name())) {
                continue;
            }
            candidates.add(item);
        }

        if (candidates.isEmpty() || !RegionJobSupport.firePreWorkEvent(snapshot, List.of(), List.of(), candidates)) {
            return;
        }

        List<ItemStack> collected = new ArrayList<>();
        List<BlockPos> points = new ArrayList<>();
        int totalCollected = 0;
        int exp = 0;
        int remainingBudget = capacity;
        long cooldownMs = behavior.overflowCooldownMs();

        for (Item item : candidates) {
            if (remainingBudget <= 0) {
                RegionJobSupport.markNotCollectibleTemporarily(item, cooldownMs);
                continue;
            }
            ItemStack baseStack = item.getItemStack();
            int amt = useRoseStacker ? RoseStackerBridge.getItemAmount(item) : baseStack.getAmount();
            if (amt <= 0) {
                continue;
            }
            BlockPos itemPos = BlockPos.of(item.getLocation());

            int take = Math.min(amt, remainingBudget);
            collected.addAll(InventoryDrops.splitToStacks(baseStack, take));
            totalCollected += take;
            remainingBudget -= take;

            if (take >= amt) {
                if (useRoseStacker) {
                    RoseStackerBridge.removeItem(item);
                } else {
                    item.remove();
                }
            } else {
                if (useRoseStacker) {
                    RoseStackerBridge.setItemAmount(item, amt - take);
                } else {
                    ItemStack rem = baseStack.clone();
                    rem.setAmount(amt - take);
                    item.setItemStack(rem);
                }
                RegionJobSupport.markNotCollectibleTemporarily(item, cooldownMs);
            }

            if (points.size() < 16) {
                points.add(itemPos);
            }
            if (ThreadLocalRandom.current().nextDouble(100.0) < level.dropExpChance()) {
                exp += job.expFor(baseStack.getType().name());
            }
        }

        if (collected.isEmpty()) {
            return;
        }

        Player owner = Bukkit.getPlayer(snapshot.ownerId());
        RegionJobSupport.ProcessedDrops processed = RegionJobSupport.processProducedDrops(
            services, world, snapshot, job, level, owner, collected
        );
        actor.submitWorkOutcome(WorkOutcome.processed(totalCollected, processed, exp, points, true));
    }
}
