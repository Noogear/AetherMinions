package com.aetherminions.job;

import com.aetherminions.actor.MinionActor;
import com.aetherminions.api.model.BlockPos;
import com.aetherminions.api.model.MinionSnapshot;
import com.aetherminions.config.JobSpec;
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

        JobSpec.JobExtras extras = job.extras();
        double range = level.range() + UpgradeModuleService.extraRange(snapshot);
        boolean unlimitedOrDrop = snapshot.linkedChest() != null
            || level.autoSell()
            || !snapshot.settings().storageEnabled()
            || services.config().main().gameplay().overflowPolicy() == com.aetherminions.config.MainConfig.OverflowPolicy.DROP;
        int capacity = unlimitedOrDrop
            ? extras.collectorMaxItemsPerCycle()
            : Math.min(extras.collectorMaxItemsPerCycle(), Math.max(0, snapshot.maxStorageItems() - snapshot.totalStoredItems()));
        if (capacity <= 0) {
            return;
        }

        List<Item> candidates = new ArrayList<>();
        for (Entity entity : world.getNearbyEntities(origin.toCenterLocation(), range, range, range)) {
            if (!(entity instanceof Item item) || !item.isValid() || item.isDead()) {
                continue;
            }
            if (RegionJobSupport.isNotCollectible(item)) {
                continue;
            }
            int maxPickupDelay = services.config().main().gameplay().maxCollectorPickupDelay();
            if (item.getPickupDelay() >= maxPickupDelay) {
                continue;
            }
            ItemStack stack = item.getItemStack();
            if (stack.getType() == Material.AIR || com.aetherminions.integration.RoseStackerBridge.getItemAmount(item) <= 0) {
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
        long cooldownMs = extras.collectorOverflowCooldownMs();

        for (Item item : candidates) {
            if (remainingBudget <= 0) {
                RegionJobSupport.markNotCollectibleTemporarily(item, cooldownMs);
                continue;
            }
            ItemStack baseStack = item.getItemStack();
            int amt = com.aetherminions.integration.RoseStackerBridge.getItemAmount(item);
            if (amt <= 0) {
                continue;
            }
            BlockPos itemPos = BlockPos.of(item.getLocation());

            int take = Math.min(amt, remainingBudget);
            appendSplitStacks(collected, baseStack, take);
            totalCollected += take;
            remainingBudget -= take;

            if (take >= amt) {
                com.aetherminions.integration.RoseStackerBridge.removeItem(item);
            } else {
                com.aetherminions.integration.RoseStackerBridge.setItemAmount(item, amt - take);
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

    private static void appendSplitStacks(List<ItemStack> out, ItemStack proto, int total) {
        int maxStack = Math.max(1, proto.getMaxStackSize());
        int rem = total;
        while (rem > 0) {
            int chunk = Math.min(rem, maxStack);
            ItemStack copy = proto.clone();
            copy.setAmount(chunk);
            out.add(copy);
            rem -= chunk;
        }
    }
}
