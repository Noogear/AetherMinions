package com.aether.minions.actor;

import com.aether.config.paper.MessageBundle;
import com.aether.minions.api.event.MinionWorkCompleteEvent;
import com.aether.minions.api.model.MinionFacing;
import com.aether.minions.api.model.MinionLogType;
import com.aether.minions.api.model.MinionUpgradeEntry;
import com.aether.minions.config.JobBehaviorSpec;
import com.aether.minions.config.JobSpec;
import com.aether.minions.config.MainConfig;
import com.aether.minions.config.PluginConfig;
import com.aether.minions.job.JobStrategy;
import com.aether.minions.job.RegionJobSupport;
import com.aether.minions.job.ToolSupport;
import com.aether.minions.job.UpgradeModuleService;
import com.aether.minions.storage.MinionStorage;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import net.kyori.adventure.text.Component;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Single-writer tick scheduler, compiled state cache, animation driver, and work-cycle
 * completion engine for {@link MinionActor}.
 */
final class MinionTickEngine {

    private static final int FLAG_COMPACTOR = 1;
    private static final int FLAG_AUTO_SMELTER = 1 << 1;
    private static final int FLAG_AUTO_SELLER = 1 << 2;
    private static final int FLAG_RANGE_EXPANDER = 1 << 3;

    private final MinionActor actor;
    private final MinionWorkCycleProcessor workProcessor;

    // Event-driven compiled tick state (zero per-tick NBT deserialization, zero map/list scans)
    private boolean toolSupported;
    private long compiledConfigRev = -1L;
    private @Nullable JobSpec compiledJob;
    private @Nullable JobSpec.JobLevelSpec compiledLevel;
    private int compiledUpgradeFlags;
    private long nextFuelExpiryMs = Long.MAX_VALUE;
    private int compiledEffectiveInterval = 40;
    private int compiledMaxStorage = 64;
    private double compiledHungerCostMultiplier = 1.0;
    private int compiledWaterRescanTicks = 200;
    private boolean compiledToolBlocked;

    private volatile boolean cachedHasWater = true;
    private volatile boolean waterScanned;

    private int actionTicks;
    private int moveTicks;
    private int talkTicks;
    private int holoRefreshTicks;
    private int waterRescanTicks;
    private int animStep;
    private int activeTalkTicksRemaining;
    private int focusHoldTicksRemaining;

    MinionTickEngine(MinionActor actor) {
        this.actor = actor;
        this.workProcessor = new MinionWorkCycleProcessor(actor, this);
    }

    int effectiveMaxStorage() { return compiledMaxStorage; }
    @Nullable JobSpec compiledJob() { return compiledJob; }
    @Nullable JobSpec.JobLevelSpec compiledLevel() { return compiledLevel; }
    double compiledHungerCostMultiplier() { return compiledHungerCostMultiplier; }
    void setFocusHoldTicksRemaining(int ticks) { this.focusHoldTicksRemaining = ticks; }

    boolean hasAutoCompactFlag() {
        return (compiledUpgradeFlags & FLAG_COMPACTOR) != 0;
    }

    boolean hasAutoSmeltFlag() {
        return (compiledUpgradeFlags & FLAG_AUTO_SMELTER) != 0;
    }

    boolean hasAutoSellFlag() {
        return (compiledUpgradeFlags & FLAG_AUTO_SELLER) != 0;
    }

    boolean hasActiveUpgrade(String moduleId) {
        if ("compactor".equalsIgnoreCase(moduleId)) return (compiledUpgradeFlags & FLAG_COMPACTOR) != 0;
        if ("auto_smelter".equalsIgnoreCase(moduleId)) return (compiledUpgradeFlags & FLAG_AUTO_SMELTER) != 0;
        if ("auto_seller".equalsIgnoreCase(moduleId)) return (compiledUpgradeFlags & FLAG_AUTO_SELLER) != 0;
        if ("range_expander".equalsIgnoreCase(moduleId)) return (compiledUpgradeFlags & FLAG_RANGE_EXPANDER) != 0;
        long now = System.currentTimeMillis();
        for (int i = 0, n = actor.upgrades.size(); i < n; i++) {
            MinionUpgradeEntry u = actor.upgrades.get(i);
            if (u.moduleId().equalsIgnoreCase(moduleId) && !u.isExpired(now)) {
                return true;
            }
        }
        return false;
    }

    void resetActionTicksToReady() {
        this.actionTicks = compiledEffectiveInterval;
    }

    boolean cachedHasWater() {
        return cachedHasWater;
    }

    boolean isWaterScanned() {
        return waterScanned;
    }

    void updateWaterCache(boolean hasWater) {
        this.cachedHasWater = hasWater;
        this.waterScanned = true;
    }

    void recompileTickState(PluginConfig cfg) {
        this.compiledConfigRev = cfg.revision();
        this.compiledJob = cfg.job(actor.jobId);
        this.compiledLevel = compiledJob != null ? compiledJob.levelConfig(actor.level) : null;
        MainConfig.ToolSettings toolCfg = cfg.main().gameplay().tools();
        this.toolSupported = ToolSupport.supportsTool(compiledJob, toolCfg);

        int flags = 0;
        long earliestExpiry = Long.MAX_VALUE;
        double moduleSpeedMul = 1.0;
        double moduleStorageMul = 1.0;
        double moduleHungerMul = 1.0;
        long now = System.currentTimeMillis();
        for (int i = 0, n = actor.upgrades.size(); i < n; i++) {
            MinionUpgradeEntry u = actor.upgrades.get(i);
            if (u.isExpired(now)) continue;
            if (u.isTimed() && u.expireAt() < earliestExpiry) {
                earliestExpiry = u.expireAt();
            }
            var spec = UpgradeModuleService.find(u.moduleId());
            if (spec != null) {
                if (spec.autoCompact()) flags |= FLAG_COMPACTOR;
                if (spec.autoSmelt()) flags |= FLAG_AUTO_SMELTER;
                if (spec.autoSell()) flags |= FLAG_AUTO_SELLER;
                if (spec.extraRange() > 0) flags |= FLAG_RANGE_EXPANDER;
                if (spec.speedMultiplier() != 1.0) moduleSpeedMul *= spec.speedMultiplier();
                if (spec.storageMultiplier() != 1.0) moduleStorageMul *= spec.storageMultiplier();
                if (spec.hungerCostMultiplier() != 1.0) moduleHungerMul *= spec.hungerCostMultiplier();
            }
        }
        var upgCfg = cfg.upgrades();
        moduleSpeedMul = Math.max(upgCfg.minSpeedMultiplier(), Math.min(upgCfg.maxSpeedMultiplier(), moduleSpeedMul));
        moduleStorageMul = Math.max(0.1, Math.min(upgCfg.maxStorageMultiplier(), moduleStorageMul));
        moduleHungerMul = Math.max(0.0, Math.min(5.0, moduleHungerMul));

        this.compiledUpgradeFlags = flags;
        this.nextFuelExpiryMs = earliestExpiry;
        this.compiledHungerCostMultiplier = moduleHungerMul;
        int baseMaxStorage = compiledLevel != null ? compiledLevel.maxStorage() : 64;
        this.compiledMaxStorage = Math.max(1, (int) Math.round(baseMaxStorage * moduleStorageMul));

        if (compiledJob != null && "fisher".equalsIgnoreCase(compiledJob.strategy())) {
            this.compiledWaterRescanTicks = compiledJob.behaviorAs(
                JobBehaviorSpec.FisherBehavior.class, JobBehaviorSpec.FisherBehavior.DEFAULT
            ).waterRescanTicks();
        } else {
            this.compiledWaterRescanTicks = 200;
        }

        this.compiledToolBlocked = toolCfg.enabled() && toolSupported
            && ((toolCfg.requirePlayerTool() && actor.cachedCustomTool == null)
                || ToolSupport.isDepletedForWork(actor.cachedCustomTool, toolCfg));

        int baseInterval = compiledLevel != null ? compiledLevel.actionIntervalTicks() : 40;
        double toolSpeedMul = ToolSupport.speedMultiplier(actor.strategy.id(), actor.cachedCustomTool, toolCfg);
        int minInterval = Math.max(1, cfg.main().gameplay().minActionIntervalTicks());
        this.compiledEffectiveInterval = Math.max(minInterval, (int) Math.round(baseInterval * toolSpeedMul * moduleSpeedMul));
    }

    void onShardTick() {
        if (actor.dormant) {
            return;
        }
        PluginConfig cfg = actor.services.config();
        if (compiledConfigRev != cfg.revision()) {
            recompileTickState(cfg);
        }
        JobSpec job = compiledJob;
        JobSpec.JobLevelSpec lv = compiledLevel;
        if (job == null || lv == null) {
            return;
        }
        MainConfig main = cfg.main();

        advanceArmAnimation(main.gameplay().disableArmAnimation());
        advanceTalkOverlay();
        advanceFocusLookReturn();

        if (actor.sceneNode != null && main.hologram().enabled() && actor.settings.hologramEnabled()) {
            holoRefreshTicks++;
            if (holoRefreshTicks >= main.hologram().updateIntervalTicks()) {
                holoRefreshTicks = 0;
                if (actor.services.hasHologramViewers(actor.id)) {
                    actor.refreshHologram(false);
                }
            }
        }

        if (waterScanned && "fisher".equals(actor.strategy.id())) {
            waterRescanTicks++;
            if (waterRescanTicks >= compiledWaterRescanTicks) {
                waterRescanTicks = 0;
                waterScanned = false;
            }
        }

        boolean canSleep = main.performance().enableDormancy()
            && animStep == 0 && activeTalkTicksRemaining == 0 && focusHoldTicksRemaining == 0;

        if (!actor.settings.working() || actor.recoveryRequired()) {
            if (canSleep) actor.setDormant(true);
            return;
        }
        if (nextFuelExpiryMs != Long.MAX_VALUE) {
            long now = System.currentTimeMillis();
            if (now >= nextFuelExpiryMs) {
                if (actor.upgrades.removeIf(u -> u.isExpired(now))) {
                    recompileTickState(cfg);
                    actor.publishChange(false, MinionStorage.DIRTY_CORE | MinionStorage.DIRTY_UPGRADES);
                }
            }
        }
        if (main.gameplay().requireOwnerOnlineToWork() && !actor.services.isOwnerOnline(actor.ownerId)) {
            if (canSleep && !actor.services.hasEntityViewers(actor.id)) actor.setDormant(true);
            return;
        }
        if (!actor.services.isChunkLoaded(actor.position)) {
            if (canSleep) actor.setDormant(true);
            return;
        }
        if (!main.gameplay().disableHunger() && actor.hunger <= 0) {
            if (canSleep && !actor.services.hasEntityViewers(actor.id)) actor.setDormant(true);
            return;
        }
        if (compiledToolBlocked) {
            if (canSleep && !actor.services.hasEntityViewers(actor.id)) actor.setDormant(true);
            return;
        }

        advanceIdleHeadLook(main, lv);
        advanceTalkTrigger(main, lv);

        actionTicks++;
        if (actionTicks >= compiledEffectiveInterval) {
            actionTicks = 0;
            boolean blockedByFullStorage = actor.strategy.requiresAvailableStorage()
                && !lv.autoSell()
                && !hasAutoSellFlag()
                && actor.settings.storageEnabled()
                && actor.linkedChest == null
                && actor.remainingStorageCapacity(lv) <= 0
                && main.gameplay().overflowPolicy() == MainConfig.OverflowPolicy.PAUSE;
            if (blockedByFullStorage) {
                return;
            }
            if (!main.gameplay().disableArmAnimation() && actor.services.hasEntityViewers(actor.id)) {
                this.animStep = 1;
            }
            actor.strategy.executeAsyncTick(actor, job, lv, actor.cachedSnapshot, actor.services);
        }
    }

    private void advanceArmAnimation(boolean disabled) {
        if (disabled || actor.sceneNode == null || animStep <= 0) {
            return;
        }
        if (!actor.services.hasEntityViewers(actor.id)) {
            animStep = 0;
            actor.sceneNode.applyArmAnimationStep(0);
            actor.sceneNode.primary().clearDirtyFlags();
            return;
        }
        int totalSteps = actor.sceneNode.animationDurationTicks();
        if (totalSteps <= 0) {
            animStep = 0;
            return;
        }
        PacketWrapper<?> swingPacket = actor.sceneNode.applyArmAnimationStep(animStep);
        if (swingPacket != null) {
            actor.services.sendNodeUpdatePackets(actor.id, List.of(swingPacket));
        } else {
            actor.flushDirtyNodePackets();
        }
        animStep++;
        if (animStep > totalSteps) {
            animStep = 0;
            PacketWrapper<?> resetPacket = actor.sceneNode.applyArmAnimationStep(0);
            if (resetPacket != null) {
                actor.services.sendNodeUpdatePackets(actor.id, List.of(resetPacket));
            } else {
                actor.flushDirtyNodePackets();
            }
        }
    }

    private void advanceFocusLookReturn() {
        if (focusHoldTicksRemaining <= 0) {
            return;
        }
        focusHoldTicksRemaining--;
        if (focusHoldTicksRemaining == 0 && actor.sceneNode != null) {
            if (!actor.services.hasEntityViewers(actor.id)) {
                return;
            }
            List<PacketWrapper<?>> reset = actor.sceneNode.buildResetFacingPackets();
            if (!reset.isEmpty()) {
                actor.services.sendNodeUpdatePackets(actor.id, reset);
            }
        }
    }

    private void advanceTalkOverlay() {
        if (activeTalkTicksRemaining <= 0) {
            return;
        }
        activeTalkTicksRemaining--;
        if (activeTalkTicksRemaining == 0 && actor.sceneNode != null) {
            actor.sceneNode.setTalkOverlay(null);
            actor.services.refreshHologramViewers(actor.sceneNode);
        }
    }

    private void advanceIdleHeadLook(MainConfig main, JobSpec.JobLevelSpec lv) {
        boolean idleLookAllowed = compiledJob != null ? compiledJob.allowsIdleHeadLook() : actor.strategy.allowsIdleHeadLook();
        if (focusHoldTicksRemaining > 0 || !idleLookAllowed || actor.sceneNode == null || !actor.services.hasEntityViewers(actor.id)) {
            return;
        }
        moveTicks++;
        if (moveTicks < lv.moveIntervalTicks()) {
            return;
        }
        moveTicks = 0;
        int chance = main.gameplay().visuals().idleLookChancePercent();
        if (chance > 0 && ThreadLocalRandom.current().nextInt(100) < chance) {
            MinionFacing[] values = MinionFacing.values();
            MinionFacing look = values[ThreadLocalRandom.current().nextInt(values.length)];
            List<PacketWrapper<?>> rot = new ArrayList<>(2);
            actor.sceneNode.primary().appendRotationPackets(look.yaw(), 0.0f, rot);
            actor.services.sendNodeUpdatePackets(actor.id, rot);
        }
    }

    private void advanceTalkTrigger(MainConfig main, JobSpec.JobLevelSpec lv) {
        if (main.gameplay().disableTalk() || actor.sceneNode == null || !actor.settings.hologramEnabled()
            || !main.hologram().enabled() || !actor.services.hasHologramViewers(actor.id)) {
            return;
        }
        talkTicks++;
        if (talkTicks < lv.talkIntervalTicks()) {
            return;
        }
        talkTicks = 0;
        List<String> lines = actor.services.config().messages().list("talk-lines");
        if (lines.isEmpty()) {
            return;
        }
        String raw = lines.get(ThreadLocalRandom.current().nextInt(lines.size()));
        Component rendered = actor.services.config().messages().deserialize(
            raw,
            MessageBundle.unparsed("owner", actor.ownerName),
            MessageBundle.unparsed("name", actor.customName),
            MessageBundle.unparsed("stat", String.valueOf(actor.stats))
        );
        actor.sceneNode.setTalkOverlay(rendered);
        activeTalkTicksRemaining = main.gameplay().talkDurationSeconds() * 20;
        actor.services.refreshHologramViewers(actor.sceneNode);
    }

    void completeWorkCycle(JobStrategy.WorkOutcome outcome) {
        workProcessor.completeWorkCycle(outcome);
    }

    int applyOfflineCatchup(int cycles, int hungerConsumed, List<ItemStack> producedDrops, int expGained) {
        return workProcessor.applyOfflineCatchup(cycles, hungerConsumed, producedDrops, expGained);
    }
}
