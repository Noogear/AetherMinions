package com.aether.minions.actor;

import com.aether.config.paper.MessageBundle;
import com.aether.minions.api.event.MinionWorkCompleteEvent;
import com.aether.minions.api.model.MinionLogType;
import com.aether.minions.config.JobBehaviorSpec;
import com.aether.minions.config.JobSpec;
import com.aether.minions.config.MainConfig;
import com.aether.minions.job.JobStrategy;
import com.aether.minions.job.RegionJobSupport;
import com.aether.minions.job.ToolSupport;
import com.aether.minions.job.UpgradeModuleService;
import com.aether.minions.storage.MinionStorage;
import org.bukkit.inventory.ItemStack;

import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Applies work-cycle outcomes, tool durability wear, drop routing/compaction/overflow,
 * and offline catch-up mutations for a single {@link MinionActor}.
 */
final class MinionWorkCycleProcessor {

    private final MinionActor actor;
    private final MinionTickEngine tickEngine;

    MinionWorkCycleProcessor(MinionActor actor, MinionTickEngine tickEngine) {
        this.actor = actor;
        this.tickEngine = tickEngine;
    }

    void completeWorkCycle(JobStrategy.WorkOutcome outcome) {
        var dispatcher = actor.services.packetDispatcher();
        if (dispatcher != null) {
            dispatcher.runInFrame(() -> completeWorkCycleInternal(outcome));
        } else {
            completeWorkCycleInternal(outcome);
        }
    }

    private void completeWorkCycleInternal(JobStrategy.WorkOutcome outcome) {
        JobSpec compiledJob = tickEngine.compiledJob();
        JobSpec job = compiledJob != null ? compiledJob : actor.resolveJobSpec();
        if (job == null) return;
        JobSpec.JobLevelSpec compiledLevel = tickEngine.compiledLevel();
        JobSpec.JobLevelSpec lv = compiledLevel != null ? compiledLevel : job.levelConfig(actor.level);
        MainConfig main = actor.services.config().main();
        boolean changed = false;
        List<ItemStack> finalDrops = outcome.drops();
        long revisionBefore = actor.revision;
        actor.beginMutationBatch();
        try {
            int baseHungerCost = job.resolveHungerCost(main.gameplay().hungerCostPerCycle());
            int hungerCost = (int) Math.round(baseHungerCost * tickEngine.compiledHungerCostMultiplier());
            int dirtyBits = MinionStorage.DIRTY_CORE;
            if (outcome.consumeHunger() && !main.gameplay().disableHunger() && actor.hunger > 0 && hungerCost > 0) {
                actor.hunger = Math.max(0, actor.hunger - hungerCost);
                changed = true;
            }
            if (outcome.workCount() > 0) {
                actor.stats += outcome.workCount();
                actor.lastWorkAt = System.currentTimeMillis();
                changed = true;
                applyToolWear(main, job, outcome.workCount());
            }
            if (outcome.expGained() > 0) {
                actor.exp += outcome.expGained();
                changed = true;
            }

            if (outcome.chestInvalidated() && main.gameplay().autoUnlinkInvalidChest() && actor.linkedChest != null) {
                actor.linkedChest = null;
                changed = true;
                actor.log(actor.id, actor.customName, MinionLogType.UNLINK_CHEST, "INVALIDATED");
                actor.services.notifyOwner(actor.ownerId, "chest.invalidated", MessageBundle.unparsed("name", actor.customName));
            }

            if (outcome.preSoldCount() > 0 && outcome.preSoldGross() > 0.0) {
                actor.finalizeEconomySale(outcome.preSaleItems(), outcome.preSoldCount(), outcome.preSoldGross(), lv).thenAccept(summary -> {
                    if (summary.itemsSold() == 0) actor.recoverUnsoldItems(outcome.preSaleItems(), summary.reviewRequired());
                });
            }

            if (!finalDrops.isEmpty()) {
                boolean effectiveAutoSmelt = lv.autoSmelt() || tickEngine.hasAutoSmeltFlag();
                if (effectiveAutoSmelt && (!outcome.dropsPreProcessed() || !main.gameplay().smeltBeforeChest())) {
                    finalDrops = RegionJobSupport.applySmeltMapping(finalDrops, actor.services.config().smeltMap());
                }
                boolean effectiveAutoSell = lv.autoSell() || tickEngine.hasAutoSellFlag();
                if (effectiveAutoSell && (!outcome.dropsPreProcessed() || !main.gameplay().sellBeforeChest())) {
                    actor.storageOps.sellDirectStacksReturningRemainder(finalDrops, lv).thenAccept(unplaced -> {
                        if (storeDrops(unplaced, main, job)) {
                            actor.publishChange(true, MinionStorage.DIRTY_CORE | MinionStorage.DIRTY_STORAGE);
                            actor.syncVisualAndAlertState(main, lv);
                        }
                    });
                } else if (storeDrops(finalDrops, main, job)) {
                    changed = true;
                    dirtyBits |= MinionStorage.DIRTY_STORAGE;
                }
            }

            if (!outcome.effectPoints().isEmpty() && actor.settings.particleEnabled() && actor.services.hasEntityViewers(actor.id)) {
                JobSpec.ParticleSpec ps = lv.appearance().particle();
                String selected = actor.settings.selectedParticle() != null ? actor.settings.selectedParticle() : ps.type();
                if (ThreadLocalRandom.current().nextDouble(100.0) <= ps.chancePercent()) {
                    actor.services.emitParticles(actor.id, selected, outcome.effectPoints(), ps.count());
                }
            }

            if (changed) {
                actor.pendingDirtyMask |= dirtyBits;
            }
        } finally {
            actor.endMutationBatch();
        }

        boolean trackLook = tickEngine.compiledJob() != null
            ? tickEngine.compiledJob().allowsIdleHeadLook()
            : actor.strategy.allowsIdleHeadLook();
        boolean lookEligible = outcome.focusPoint() != null
            && actor.sceneNode != null
            && main.gameplay().visuals().targetLookTracking()
            && trackLook
            && actor.services.hasEntityViewers(actor.id);
        boolean alreadyCommitted = actor.revision != revisionBefore;
        int pendingMask = actor.pendingDirtyMask;
        actor.pendingDirtyMask = 0;
        if (changed || lookEligible) {
            boolean commitChanged = changed && !alreadyCommitted;
            int commitMask = commitChanged ? (pendingMask == 0 ? MinionStorage.DIRTY_CORE : pendingMask) : 0;
            boolean lookSent = actor.commitWorkCycleVisuals(
                commitChanged, commitMask, lookEligible ? outcome.focusPoint() : null, main, lv
            );
            if (changed && !commitChanged) {
                // A synchronous callback committed the snapshot first; still reconcile visual/alert state.
                actor.syncVisualAndAlertState(main, lv);
            }
            if (lookSent) {
                tickEngine.setFocusHoldTicksRemaining(main.gameplay().visuals().focusLookHoldTicks());
            }
        }

        if ((outcome.workCount() > 0 || !finalDrops.isEmpty() || outcome.expGained() > 0)
            && MinionWorkCompleteEvent.getHandlerList().getRegisteredListeners().length > 0) {
            actor.services.dispatchEvent(new MinionWorkCompleteEvent(
                actor.cachedSnapshot,
                outcome.workCount(),
                finalDrops,
                outcome.expGained()
            ));
        }
    }

    private void applyToolWear(MainConfig main, JobSpec job, int workCount) {
        MainConfig.ToolSettings toolCfg = main.gameplay().tools();
        if (!toolCfg.enabled() || !toolCfg.consumeDurability() || actor.customToolBytes == null
            || !ToolSupport.supportsTool(job, toolCfg)) {
            return;
        }
        ItemStack currentTool = actor.cachedCustomTool;
        ToolSupport.DurabilityOutcome dmg = ToolSupport.consumeDurability(currentTool, workCount, actor.exp, toolCfg);
        boolean accepted = !dmg.changed() || actor.services.syncToolWear(actor.id, currentTool, dmg.updatedTool());
        if (accepted && dmg.expConsumed() > 0) {
            actor.exp = Math.max(0, actor.exp - dmg.expConsumed());
        }
        if (accepted && dmg.changed()) {
            actor.cachedCustomTool = dmg.updatedTool();
            actor.toolDirty = true;
            tickEngine.recompileTickState(actor.services.config());
            if (dmg.status() == ToolSupport.DurabilityStatus.BROKEN) {
                // The tool is gone: drop persisted bytes immediately so snapshots/jobs never see a ghost tool.
                actor.customToolBytes = null;
                actor.toolDirty = false;
                actor.applyEquipmentToSceneNode();
            }
            if (dmg.status() == ToolSupport.DurabilityStatus.PAUSED_LOW_DURABILITY) {
                actor.settings = actor.settings.withWorking(false);
                actor.log(actor.id, actor.customName, MinionLogType.TOOL_BREAK, "PAUSED_LOW_DURABILITY");
                actor.services.notifyOwner(actor.ownerId, "tool.paused-durability", MessageBundle.unparsed("name", actor.customName));
            } else if (dmg.status() == ToolSupport.DurabilityStatus.BROKEN) {
                actor.log(actor.id, actor.customName, MinionLogType.TOOL_BREAK, "BROKEN");
                actor.services.notifyOwner(actor.ownerId, "tool.broken", MessageBundle.unparsed("name", actor.customName));
            }
        }
    }

    private boolean storeDrops(List<ItemStack> items, MainConfig main, JobSpec job) {
        if (items.isEmpty()) return false;
        MinionActor.StorageInsertResult inserted = actor.settings.storageEnabled()
            ? actor.insertIntoStorageWithOverflow(items, tickEngine.effectiveMaxStorage())
            : new MinionActor.StorageInsertResult(0, items);
        if (inserted.inserted() > 0 && !actor.storageSalePending() && tickEngine.hasAutoCompactFlag()) {
            if (UpgradeModuleService.compactStorageInPlace(actor.storage) > 0) {
                actor.storageOps.rebuildStorageIndex();
            }
        }
        if (!inserted.overflow().isEmpty() && shouldDropOverflow(main) && actor.services.regionDispatcher() != null) {
            List<ItemStack> payload = List.copyOf(inserted.overflow());
            long cooldown = job.behaviorAs(
                JobBehaviorSpec.CollectorBehavior.class, JobBehaviorSpec.CollectorBehavior.DEFAULT
            ).overflowCooldownMs();
            actor.services.regionDispatcher().submitChunkTask(actor.position,
                () -> RegionJobSupport.dropItemsAtPosition(actor.position, payload, cooldown));
        }
        return inserted.inserted() > 0;
    }

    boolean shouldDropOverflow(MainConfig main) {
        if (!actor.settings.storageEnabled()) return main.gameplay().dropWhenStorageDisabled();
        return main.gameplay().overflowPolicy() == MainConfig.OverflowPolicy.DROP;
    }

    int applyOfflineCatchup(int cycles, int hungerConsumed, List<ItemStack> producedDrops, int expGained) {
        if (actor.recoveryRequired() || (cycles <= 0 && producedDrops.isEmpty())) {
            actor.lastWorkAt = System.currentTimeMillis();
            return 0;
        }
        JobSpec job = actor.resolveJobSpec();
        JobSpec.JobLevelSpec lv = job != null ? job.levelConfig(actor.level) : null;
        int maxStorage = tickEngine.effectiveMaxStorage();
        if (hungerConsumed > 0) {
            actor.hunger = Math.max(0, actor.hunger - hungerConsumed);
        }
        actor.stats += Math.max(0, cycles);
        actor.exp += Math.max(0, expGained);
        int inserted = 0;
        if (!producedDrops.isEmpty()) {
            MinionActor.StorageInsertResult res = actor.insertIntoStorageWithOverflow(producedDrops, maxStorage);
            inserted += res.inserted();
        }
        actor.lastWorkAt = System.currentTimeMillis();
        actor.publishChange(true, inserted > 0 ? (MinionStorage.DIRTY_CORE | MinionStorage.DIRTY_STORAGE) : MinionStorage.DIRTY_CORE);
        actor.syncVisualAndAlertState(actor.services.config().main(), lv);
        actor.log(actor.ownerId, actor.ownerName, MinionLogType.OFFLINE_CATCHUP, "cycles=" + cycles + ",items=" + inserted);
        return inserted;
    }
}
