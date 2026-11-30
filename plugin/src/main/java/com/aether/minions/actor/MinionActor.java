package com.aether.minions.actor;

import com.aether.minions.api.appearance.ItemTemplateSpec;
import com.aether.minions.api.appearance.MinionSkinSpec;
import com.aether.minions.api.appearance.SkinSource;
import com.aether.minions.api.event.MinionFeedEvent;
import com.aether.minions.api.event.MinionSellEvent;
import com.aether.minions.api.event.MinionUpgradeEvent;
import com.aether.minions.api.event.MinionWorkCompleteEvent;
import com.aether.minions.api.model.BlockPos;
import com.aether.minions.api.model.EntityModelType;
import com.aether.minions.api.model.MinionFacing;
import com.aether.minions.api.model.MinionLogEntry;
import com.aether.minions.api.model.MinionLogType;
import com.aether.minions.api.model.MinionSettings;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.api.model.MinionStorageEntry;
import com.aether.minions.api.model.MinionUpgradeEntry;
import com.aether.minions.job.ToolSupport;
import com.aether.common.metrics.SlidingSalesTracker;
import com.aether.common.format.NumberFormatUtil;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import com.aether.minions.appearance.ItemFactory;
import com.aether.minions.appearance.SkinService;
import com.aether.minions.config.JobSpec;
import com.aether.minions.config.MainConfig;
import com.aether.minions.config.MessageService;
import com.aether.minions.config.MinionPoseSpec;
import com.aether.minions.config.PluginConfig;
import com.aether.minions.config.SkinsConfig;
import com.aether.minions.job.JobServices;
import com.aether.minions.job.JobStrategy;
import com.aether.minions.job.RegionJobSupport;
import com.aether.minions.packet.AnimationStyle;
import com.aether.packet.EntityIdAllocator;
import com.aether.minions.packet.MinionSceneNode;
import com.aether.minions.packet.PacketInteractionRouter;
import com.aether.minions.runtime.WorkerShard;
import com.aether.minions.storage.MinionStorage;
import com.github.retrooper.packetevents.protocol.player.EquipmentSlot;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.text.DecimalFormat;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Single-writer shard actor owning one minion's runtime state, virtual scene node,
 * internal storage transactions, upgrades, feeding, skin swaps, and lock-free snapshot publication.
 */
public final class MinionActor {

    public record StorageInsertResult(int inserted, List<ItemStack> overflow) {
    }

    public record UpgradeResult(boolean success, String messageKey, int newLevel, double paid) {
    }

    public record SellSummary(int itemsSold, double grossMoney, double netMoney, double taxPercent) {
        public static final SellSummary EMPTY = new SellSummary(0, 0.0, 0.0, 0.0);
    }

    private final UUID id;
    private final UUID ownerId;
    private final WorkerShard shard;
    private final JobServices services;
    private final @Nullable EntityIdAllocator entityIdAllocator;
    private final @Nullable MinionSceneNode sceneNode;
    private final CopyOnWriteArrayList<Consumer<MinionSnapshot>> snapshotListeners = new CopyOnWriteArrayList<>();
    private final AtomicBoolean regionJobInFlight = new AtomicBoolean(false);

    private String ownerName;
    private String jobId;
    private JobStrategy strategy;
    private String customName;
    private final BlockPos position;
    private MinionFacing facing;
    private int level;
    private long stats;
    private int exp;
    private int hunger;
    private @Nullable String skinId;
    private @Nullable BlockPos linkedChest;
    private MinionSettings settings;
    private final Set<UUID> trustedPlayers = new LinkedHashSet<>();
    private final List<MinionStorageEntry> storage = new ArrayList<>();
    private final List<MinionUpgradeEntry> upgrades = new ArrayList<>();
    private final SlidingSalesTracker salesTracker = new SlidingSalesTracker();
    private static final int FLAG_COMPACTOR = 1;
    private static final int FLAG_AUTO_SMELTER = 1 << 1;
    private static final int FLAG_AUTO_SELLER = 1 << 2;
    private static final int FLAG_RANGE_EXPANDER = 1 << 3;

    private @Nullable byte[] customToolBytes;
    private @Nullable ItemStack cachedCustomTool;
    private long lastWorkAt;
    private volatile boolean dormant = false;

    // Event-driven compiled tick state (zero per-tick NBT deserialization, zero map/list scans)
    private final boolean toolSupported;
    private long compiledConfigRev = -1L;
    private @Nullable JobSpec compiledJob;
    private @Nullable JobSpec.JobLevelSpec compiledLevel;
    private int compiledUpgradeFlags = 0;
    private long nextFuelExpiryMs = Long.MAX_VALUE;
    private int compiledEffectiveInterval = 40;
    private boolean compiledToolBlocked = false;

    private long revision = 1L;
    private volatile MinionSnapshot cachedSnapshot;
    private volatile boolean cachedHasWater = true;
    private volatile boolean waterScanned = false;

    private int actionTicks;
    private int moveTicks;
    private int talkTicks;
    private int holoRefreshTicks;
    private int waterRescanTicks;
    private int animStep;
    private int activeTalkTicksRemaining;
    private int focusHoldTicksRemaining;
    private MinionSceneNode.VisualState lastVisualState = MinionSceneNode.VisualState.WORKING;

    public MinionActor(
        MinionStorage.StoredMinion stored,
        JobStrategy strategy,
        WorkerShard shard,
        JobServices services,
        @Nullable EntityIdAllocator entityIdAllocator,
        @Nullable MinionSceneNode sceneNode
    ) {
        this.id = stored.id();
        this.ownerId = stored.ownerId();
        this.ownerName = stored.ownerName();
        this.jobId = stored.jobId();
        this.strategy = strategy;
        this.customName = stored.customName();
        this.position = stored.position();
        this.facing = stored.facing();
        this.level = Math.max(1, stored.level());
        this.stats = Math.max(0L, stored.stats());
        this.exp = Math.max(0, stored.exp());
        this.hunger = Math.max(0, stored.hunger());
        this.skinId = stored.skinId();
        this.linkedChest = stored.linkedChest();
        this.settings = stored.settings() != null ? stored.settings() : MinionSettings.DEFAULTS;
        if (stored.trustedPlayers() != null) {
            this.trustedPlayers.addAll(stored.trustedPlayers());
        }
        if (stored.storage() != null) {
            this.storage.addAll(stored.storage());
        }
        this.toolSupported = ToolSupport.supportsTool(strategy.id());
        this.customToolBytes = stored.customToolBytes();
        this.cachedCustomTool = ToolSupport.deserializeTool(this.customToolBytes);
        this.lastWorkAt = stored.lastWorkAt() > 0L ? stored.lastWorkAt() : System.currentTimeMillis();
        if (stored.upgrades() != null) {
            this.upgrades.addAll(stored.upgrades());
        }
        this.shard = shard;
        this.services = services;
        this.entityIdAllocator = entityIdAllocator;
        this.sceneNode = sceneNode;
        recompileTickState(services.config());
        this.cachedSnapshot = buildSnapshot();
        if (sceneNode != null) {
            applyVisualStateInitial();
        }
    }

    public UUID id() {
        return id;
    }

    public UUID ownerId() {
        return ownerId;
    }

    public WorkerShard shard() {
        return shard;
    }

    public JobStrategy strategy() {
        return strategy;
    }

    public @Nullable MinionSceneNode sceneNode() {
        return sceneNode;
    }

    public MinionSnapshot snapshot() {
        return cachedSnapshot;
    }

    public boolean isDormant() {
        return dormant;
    }

    public void setDormant(boolean dormant) {
        if (this.dormant == dormant) {
            return;
        }
        this.dormant = dormant;
        if (dormant) {
            this.lastWorkAt = System.currentTimeMillis();
            services.markDirty(id);
        }
    }

    public long lastWorkAt() {
        return lastWorkAt;
    }

    public void touchLastWorkAt(long timestampMs) {
        if (timestampMs > this.lastWorkAt) {
            this.lastWorkAt = timestampMs;
        }
    }

    public SlidingSalesTracker salesTracker() {
        return salesTracker;
    }

    public double recentSalesRevenue() {
        long windowMs = services.config().main().gameplay().salesWindowSeconds() * 1000L;
        return salesTracker.snapshot(System.currentTimeMillis(), windowMs).revenueDouble();
    }

    public long recentSalesItems() {
        long windowMs = services.config().main().gameplay().salesWindowSeconds() * 1000L;
        return salesTracker.snapshot(System.currentTimeMillis(), windowMs).soldItems();
    }

    public @Nullable ItemStack customTool() {
        return cachedCustomTool != null ? cachedCustomTool.clone() : null;
    }

    /** Equips or swaps a player-supplied enchanted tool, returning the previously equipped tool if any. */
    public @Nullable ItemStack equipCustomTool(UUID actorId, String actorName, @Nullable ItemStack nextTool) {
        ItemStack previous = this.cachedCustomTool != null ? this.cachedCustomTool.clone() : null;
        byte[] serialized = ToolSupport.serializeTool(nextTool);
        this.customToolBytes = serialized;
        this.cachedCustomTool = nextTool != null && !nextTool.getType().isAir() ? nextTool.clone() : null;
        if (this.cachedCustomTool != null) {
            this.cachedCustomTool.setAmount(1);
        }
        recompileTickState(services.config());
        applyEquipmentToSceneNode();
        publishChange(true);
        syncVisualAndAlertState(services.config().main(), resolveLevelSpec());
        if (nextTool != null && !nextTool.getType().isAir()) {
            log(actorId, actorName, MinionLogType.TOOL_EQUIP, nextTool.getType().name());
        } else if (previous != null) {
            log(actorId, actorName, MinionLogType.TOOL_UNEQUIP, previous.getType().name());
        }
        return previous;
    }

    public @Nullable ItemStack unequipCustomTool(UUID actorId, String actorName) {
        if (this.customToolBytes == null) {
            return null;
        }
        return equipCustomTool(actorId, actorName, null);
    }

    public List<MinionUpgradeEntry> upgrades() {
        return List.copyOf(upgrades);
    }

    public boolean hasActiveUpgrade(String moduleId) {
        if ("compactor".equalsIgnoreCase(moduleId)) {
            return (compiledUpgradeFlags & FLAG_COMPACTOR) != 0;
        }
        if ("auto_smelter".equalsIgnoreCase(moduleId)) {
            return (compiledUpgradeFlags & FLAG_AUTO_SMELTER) != 0;
        }
        if ("auto_seller".equalsIgnoreCase(moduleId)) {
            return (compiledUpgradeFlags & FLAG_AUTO_SELLER) != 0;
        }
        if ("range_expander".equalsIgnoreCase(moduleId)) {
            return (compiledUpgradeFlags & FLAG_RANGE_EXPANDER) != 0;
        }
        long now = System.currentTimeMillis();
        for (int i = 0, n = upgrades.size(); i < n; i++) {
            MinionUpgradeEntry u = upgrades.get(i);
            if (u.moduleId().equalsIgnoreCase(moduleId) && !u.isExpired(now)) {
                return true;
            }
        }
        return false;
    }

    private void recompileTickState(PluginConfig cfg) {
        this.compiledConfigRev = cfg.revision();
        this.compiledJob = cfg.job(jobId);
        this.compiledLevel = compiledJob != null ? compiledJob.levelConfig(level) : null;

        int flags = 0;
        long earliestExpiry = Long.MAX_VALUE;
        double fuelSpeedMul = 1.0;
        long now = System.currentTimeMillis();
        for (int i = 0, n = upgrades.size(); i < n; i++) {
            MinionUpgradeEntry u = upgrades.get(i);
            if (u.isExpired(now)) {
                continue;
            }
            if (u.isTimed() && u.expireAt() < earliestExpiry) {
                earliestExpiry = u.expireAt();
            }
            var spec = com.aether.minions.job.UpgradeModuleService.find(u.moduleId());
            if (spec != null) {
                switch (spec.type()) {
                    case COMPACTOR -> flags |= FLAG_COMPACTOR;
                    case AUTO_SMELTER -> flags |= FLAG_AUTO_SMELTER;
                    case AUTO_SELLER -> flags |= FLAG_AUTO_SELLER;
                    case RANGE_EXPANDER -> flags |= FLAG_RANGE_EXPANDER;
                    case FUEL -> fuelSpeedMul = Math.min(fuelSpeedMul, spec.speedMultiplier());
                }
            }
        }
        this.compiledUpgradeFlags = flags;
        this.nextFuelExpiryMs = earliestExpiry;

        MainConfig.ToolSettings toolCfg = cfg.main().gameplay().tools();
        this.compiledToolBlocked = toolCfg.enabled() && toolSupported
            && ((toolCfg.requirePlayerTool() && cachedCustomTool == null)
                || ToolSupport.isDepletedForWork(cachedCustomTool, toolCfg));

        int baseInterval = compiledLevel != null ? compiledLevel.actionIntervalTicks() : 40;
        double toolSpeedMul = ToolSupport.speedMultiplier(strategy.id(), cachedCustomTool, toolCfg);
        this.compiledEffectiveInterval = Math.max(4, (int) Math.round(baseInterval * toolSpeedMul * fuelSpeedMul));
    }

    public @Nullable MinionUpgradeEntry installUpgrade(UUID actorId, String actorName, MinionUpgradeEntry next) {
        MinionUpgradeEntry previous = null;
        for (int i = 0; i < upgrades.size(); i++) {
            if (upgrades.get(i).slotIndex() == next.slotIndex()) {
                previous = upgrades.set(i, next);
                break;
            }
        }
        if (previous == null) {
            upgrades.add(next);
        }
        recompileTickState(services.config());
        publishChange(true);
        log(actorId, actorName, MinionLogType.UPGRADE_EQUIP, next.moduleId() + "@" + next.slotIndex());
        return previous;
    }

    public @Nullable MinionUpgradeEntry removeUpgrade(UUID actorId, String actorName, int slotIndex) {
        for (int i = 0; i < upgrades.size(); i++) {
            if (upgrades.get(i).slotIndex() == slotIndex) {
                MinionUpgradeEntry removed = upgrades.remove(i);
                recompileTickState(services.config());
                publishChange(true);
                log(actorId, actorName, MinionLogType.UPGRADE_UNEQUIP, removed.moduleId() + "@" + slotIndex);
                return removed;
            }
        }
        return null;
    }

    public List<ItemStack> drainRefundableUpgradeItems() {
        if (upgrades.isEmpty()) {
            return List.of();
        }
        long now = System.currentTimeMillis();
        List<ItemStack> out = new ArrayList<>();
        for (MinionUpgradeEntry entry : upgrades) {
            if (entry.isTimed() || entry.isExpired(now)) {
                continue;
            }
            ItemStack item = ToolSupport.deserializeTool(entry.itemBytes());
            if (item != null && !item.getType().isAir()) {
                out.add(item);
            }
        }
        upgrades.clear();
        return out;
    }

    public int applyOfflineCatchup(int cycles, int hungerConsumed, List<ItemStack> producedDrops, int expGained, double directSellGross, int directSellItems) {
        if (cycles <= 0 && producedDrops.isEmpty() && directSellItems <= 0) {
            this.lastWorkAt = System.currentTimeMillis();
            return 0;
        }
        JobSpec job = resolveJobSpec();
        JobSpec.JobLevelSpec lv = job != null ? job.levelConfig(level) : null;
        int maxStorage = lv != null ? lv.maxStorage() : 64;
        if (hungerConsumed > 0) {
            this.hunger = Math.max(0, this.hunger - hungerConsumed);
        }
        this.stats += Math.max(0, cycles);
        this.exp += Math.max(0, expGained);
        int inserted = 0;
        if (directSellItems > 0 && directSellGross > 0.0 && lv != null) {
            finalizeEconomySale(directSellItems, directSellGross, lv);
            inserted += directSellItems;
        }
        if (!producedDrops.isEmpty()) {
            StorageInsertResult res = insertIntoStorageWithOverflow(producedDrops, maxStorage);
            inserted += res.inserted();
        }
        this.lastWorkAt = System.currentTimeMillis();
        publishChange(true);
        syncVisualAndAlertState(services.config().main(), lv);
        log(ownerId, ownerName, MinionLogType.OFFLINE_CATCHUP, "cycles=" + cycles + ",items=" + inserted);
        return inserted;
    }

    public void addSnapshotListener(Consumer<MinionSnapshot> listener) {
        snapshotListeners.addIfAbsent(listener);
    }

    public void removeSnapshotListener(Consumer<MinionSnapshot> listener) {
        snapshotListeners.remove(listener);
    }

    public boolean tryBeginRegionJob() {
        return regionJobInFlight.compareAndSet(false, true);
    }

    public void finishRegionJob() {
        regionJobInFlight.set(false);
    }

    public boolean cachedHasWater() {
        return cachedHasWater;
    }

    public boolean isWaterScanned() {
        return waterScanned;
    }

    public void updateWaterCache(boolean hasWater) {
        this.cachedHasWater = hasWater;
        this.waterScanned = true;
    }

    public void onShardTick() {
        if (dormant) {
            return;
        }
        PluginConfig cfg = services.config();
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

        if (sceneNode != null && main.hologram().enabled() && settings.hologramEnabled()) {
            holoRefreshTicks++;
            if (holoRefreshTicks >= main.hologram().updateIntervalTicks()) {
                holoRefreshTicks = 0;
                if (services.hasHologramViewers(id)) {
                    refreshHologram(false);
                }
            }
        }

        if (waterScanned && "fisher".equals(strategy.id())) {
            waterRescanTicks++;
            if (waterRescanTicks >= 200) {
                waterRescanTicks = 0;
                waterScanned = false;
            }
        }

        if (!settings.working()) {
            return;
        }
        if (nextFuelExpiryMs != Long.MAX_VALUE) {
            long now = System.currentTimeMillis();
            if (now >= nextFuelExpiryMs) {
                if (upgrades.removeIf(u -> u.isExpired(now))) {
                    recompileTickState(cfg);
                    publishChange(false);
                }
            }
        }
        if (main.gameplay().requireOwnerOnlineToWork() && !services.isOwnerOnline(ownerId)) {
            return;
        }
        if (!services.isChunkLoaded(position)) {
            return;
        }
        if (!main.gameplay().disableHunger() && hunger <= 0) {
            return;
        }
        if (compiledToolBlocked) {
            return;
        }

        advanceIdleHeadLook(main, lv);
        advanceTalkTrigger(main, lv);

        actionTicks++;
        if (actionTicks >= compiledEffectiveInterval) {
            actionTicks = 0;
            boolean blockedByFullStorage = strategy.requiresAvailableStorage()
                && !lv.autoSell()
                && settings.storageEnabled()
                && linkedChest == null
                && remainingStorageCapacity(lv) <= 0
                && main.gameplay().overflowPolicy() == MainConfig.OverflowPolicy.PAUSE;
            if (blockedByFullStorage) {
                return;
            }
            if (!main.gameplay().disableArmAnimation()) {
                this.animStep = 1;
            }
            strategy.executeAsyncTick(this, job, lv, cachedSnapshot, services);
        }
    }

    private void advanceArmAnimation(boolean disabled) {
        if (disabled || sceneNode == null || animStep <= 0) {
            return;
        }
        PacketWrapper<?> swingPacket = sceneNode.applyArmAnimationStep(animStep);
        if (swingPacket != null) {
            services.sendNodeUpdatePackets(id, List.of(swingPacket));
        } else {
            flushDirtyNodePackets();
        }
        animStep++;
        if (animStep > MinionSceneNode.ANIMATION_TOTAL_STEPS) {
            animStep = 0;
            PacketWrapper<?> resetPacket = sceneNode.applyArmAnimationStep(0);
            if (resetPacket != null) {
                services.sendNodeUpdatePackets(id, List.of(resetPacket));
            } else {
                flushDirtyNodePackets();
            }
        }
    }

    private void advanceFocusLookReturn() {
        if (focusHoldTicksRemaining <= 0) {
            return;
        }
        focusHoldTicksRemaining--;
        if (focusHoldTicksRemaining == 0 && sceneNode != null) {
            List<PacketWrapper<?>> reset = sceneNode.buildResetFacingPackets();
            if (!reset.isEmpty()) {
                services.sendNodeUpdatePackets(id, reset);
            }
        }
    }

    private void advanceTalkOverlay() {
        if (activeTalkTicksRemaining <= 0) {
            return;
        }
        activeTalkTicksRemaining--;
        if (activeTalkTicksRemaining == 0 && sceneNode != null) {
            sceneNode.setTalkOverlay(null);
            services.refreshHologramViewers(sceneNode);
        }
    }

    private void advanceIdleHeadLook(MainConfig main, JobSpec.JobLevelSpec lv) {
        if (focusHoldTicksRemaining > 0 || !strategy.allowsIdleHeadLook() || sceneNode == null) {
            return;
        }
        moveTicks++;
        if (moveTicks < lv.moveIntervalTicks()) {
            return;
        }
        moveTicks = 0;
        if (ThreadLocalRandom.current().nextInt(100) < 35) {
            MinionFacing[] values = MinionFacing.values();
            MinionFacing look = values[ThreadLocalRandom.current().nextInt(values.length)];
            List<PacketWrapper<?>> rot = new ArrayList<>(2);
            sceneNode.primary().appendRotationPackets(look.yaw(), 0.0f, rot);
            services.sendNodeUpdatePackets(id, rot);
        }
    }

    private void advanceTalkTrigger(MainConfig main, JobSpec.JobLevelSpec lv) {
        if (main.gameplay().disableTalk() || sceneNode == null || !settings.hologramEnabled() || !main.hologram().enabled()) {
            return;
        }
        talkTicks++;
        if (talkTicks < lv.talkIntervalTicks()) {
            return;
        }
        talkTicks = 0;
        List<String> lines = services.config().messages().talkLines();
        if (lines.isEmpty()) {
            return;
        }
        String raw = lines.get(ThreadLocalRandom.current().nextInt(lines.size()));
        Component rendered = services.config().messages().deserialize(
            raw,
            MessageService.unparsed("owner", ownerName),
            MessageService.unparsed("name", customName)
        );
        sceneNode.setTalkOverlay(rendered);
        activeTalkTicksRemaining = main.gameplay().talkDurationSeconds() * 20;
        services.refreshHologramViewers(sceneNode);
    }

    public void submitWorkOutcome(JobStrategy.WorkOutcome outcome) {
        shard.execute(() -> completeWorkCycle(outcome));
    }

    public void completeWorkCycle(JobStrategy.WorkOutcome outcome) {
        JobSpec job = resolveJobSpec();
        if (job == null) {
            return;
        }
        JobSpec.JobLevelSpec lv = job.levelConfig(level);
        MainConfig main = services.config().main();
        boolean changed = false;

        if (outcome.consumeHunger() && !main.gameplay().disableHunger() && hunger > 0) {
            hunger = Math.max(0, hunger - 1);
            changed = true;
        }
        if (outcome.workCount() > 0) {
            stats += outcome.workCount();
            this.lastWorkAt = System.currentTimeMillis();
            changed = true;
            MainConfig.ToolSettings toolCfg = main.gameplay().tools();
            if (toolCfg.enabled() && toolCfg.consumeDurability() && customToolBytes != null
                && ToolSupport.supportsTool(strategy.id())) {
                ItemStack currentTool = this.cachedCustomTool;
                ToolSupport.DurabilityOutcome dmg = ToolSupport.consumeDurability(
                    currentTool, outcome.workCount(), this.exp, toolCfg
                );
                if (dmg.expConsumed() > 0) {
                    this.exp = Math.max(0, this.exp - dmg.expConsumed());
                }
                if (dmg.changed()) {
                    this.cachedCustomTool = dmg.updatedTool();
                    this.customToolBytes = ToolSupport.serializeTool(dmg.updatedTool());
                    recompileTickState(services.config());
                    applyEquipmentToSceneNode();
                    if (dmg.status() == ToolSupport.DurabilityStatus.PAUSED_LOW_DURABILITY) {
                        this.settings = this.settings.withWorking(false);
                        log(id, customName, MinionLogType.TOOL_BREAK, "PAUSED_LOW_DURABILITY");
                        services.notifyOwner(ownerId, "tool-paused-durability", MessageService.unparsed("name", customName));
                    } else if (dmg.status() == ToolSupport.DurabilityStatus.BROKEN) {
                        log(id, customName, MinionLogType.TOOL_BREAK, "BROKEN");
                        services.notifyOwner(ownerId, "tool-broken", MessageService.unparsed("name", customName));
                    }
                }
            }
        }
        if (outcome.expGained() > 0) {
            exp += outcome.expGained();
            changed = true;
        }

        if (outcome.chestInvalidated() && main.gameplay().autoUnlinkInvalidChest() && linkedChest != null) {
            this.linkedChest = null;
            changed = true;
            log(id, customName, MinionLogType.UNLINK_CHEST, "INVALIDATED");
            services.notifyOwner(ownerId, "chest-invalidated", MessageService.unparsed("name", customName));
        }

        if (outcome.preSoldCount() > 0 && outcome.preSoldGross() > 0.0) {
            SellSummary preSold = finalizeEconomySale(outcome.preSoldCount(), outcome.preSoldGross(), lv);
            if (preSold.itemsSold() > 0) {
                changed = true;
            }
        }

        List<ItemStack> finalDrops = outcome.drops();
        if (!finalDrops.isEmpty()) {
            boolean effectiveAutoSmelt = lv.autoSmelt() || hasActiveUpgrade("auto_smelter");
            if (effectiveAutoSmelt && (!outcome.dropsPreProcessed() || !main.gameplay().smeltBeforeChest())) {
                finalDrops = com.aether.minions.job.RegionJobSupport.applySmeltMapping(finalDrops, services.config().smeltMap());
            }
            List<ItemStack> unplaced;
            boolean effectiveAutoSell = lv.autoSell() || hasActiveUpgrade("auto_seller");
            if (effectiveAutoSell && (!outcome.dropsPreProcessed() || !main.gameplay().sellBeforeChest())) {
                List<ItemStack> unsold = sellDirectStacksReturningRemainder(finalDrops, lv);
                if (unsold.size() < finalDrops.size()) {
                    changed = true;
                }
                unplaced = unsold;
            } else {
                unplaced = finalDrops;
            }

            if (!unplaced.isEmpty()) {
                List<ItemStack> overflow;
                if (settings.storageEnabled()) {
                    StorageInsertResult inserted = insertIntoStorageWithOverflow(unplaced, lv.maxStorage());
                    if (inserted.inserted() > 0) {
                        if (hasActiveUpgrade("compactor")) {
                            com.aether.minions.job.UpgradeModuleService.compactStorageInPlace(storage);
                        }
                        changed = true;
                    }
                    overflow = inserted.overflow();
                } else {
                    overflow = unplaced;
                }

                if (!overflow.isEmpty() && shouldDropOverflow(main) && services.regionDispatcher() != null) {
                    List<ItemStack> dropPayload = List.copyOf(overflow);
                    long cooldownMs = job.extras().collectorOverflowCooldownMs();
                    services.regionDispatcher().submitChunkTask(
                        position,
                        () -> com.aether.minions.job.RegionJobSupport.dropItemsAtPosition(position, dropPayload, cooldownMs)
                    );
                }
            }
        }

        if (outcome.focusPoint() != null
            && sceneNode != null
            && main.gameplay().visuals().targetLookTracking()
            && strategy.allowsIdleHeadLook()) {
            List<PacketWrapper<?>> look = sceneNode.buildLookAtPackets(outcome.focusPoint());
            if (!look.isEmpty()) {
                services.sendNodeUpdatePackets(id, look);
                this.focusHoldTicksRemaining = main.gameplay().visuals().focusLookHoldTicks();
            }
        }

        if (!outcome.effectPoints().isEmpty() && settings.particleEnabled()) {
            JobSpec.ParticleSpec ps = job.particle();
            String selected = settings.selectedParticle() != null ? settings.selectedParticle() : ps.type();
            if (ThreadLocalRandom.current().nextDouble(100.0) <= ps.chancePercent()) {
                services.emitParticles(id, selected, outcome.effectPoints(), ps.count());
            }
        }

        if (changed) {
            publishChange(true);
            syncVisualAndAlertState(main, lv);
        }

        if (outcome.workCount() > 0 || !finalDrops.isEmpty() || outcome.expGained() > 0) {
            services.dispatchEvent(new MinionWorkCompleteEvent(
                cachedSnapshot,
                outcome.workCount(),
                finalDrops,
                outcome.expGained()
            ));
        }
    }

    private boolean shouldDropOverflow(MainConfig main) {
        if (!settings.storageEnabled()) {
            return main.gameplay().dropWhenStorageDisabled();
        }
        return main.gameplay().overflowPolicy() == MainConfig.OverflowPolicy.DROP;
    }

    public SellSummary recordExternalSaleQuiet(int itemsSold, double grossMoney) {
        if (itemsSold <= 0 || grossMoney <= 0.0) {
            return SellSummary.EMPTY;
        }
        JobSpec job = resolveJobSpec();
        if (job == null) {
            return SellSummary.EMPTY;
        }
        JobSpec.JobLevelSpec lv = job.levelConfig(level);
        SellSummary summary = finalizeEconomySale(itemsSold, grossMoney, lv);
        if (summary.itemsSold() > 0) {
            log(id, customName, MinionLogType.SELL, summary.itemsSold() + " -> " + formatNumber(summary.netMoney()));
        }
        return summary;
    }

    public void recordExternalSale(int itemsSold, double grossMoney) {
        if (itemsSold <= 0 || grossMoney <= 0.0) {
            return;
        }
        JobSpec job = resolveJobSpec();
        if (job == null) {
            return;
        }
        JobSpec.JobLevelSpec lv = job.levelConfig(level);
        SellSummary summary = finalizeEconomySale(itemsSold, grossMoney, lv);
        if (summary.itemsSold() > 0) {
            stats += summary.itemsSold();
            publishChange(true);
            if (job.extras().sellerNotify() && summary.netMoney() >= job.extras().sellerMinNotifyMoney()) {
                services.notifyOwner(
                    ownerId,
                    "seller-auto-sold",
                    MessageService.unparsed("name", customName),
                    MessageService.unparsed("amount", String.valueOf(summary.itemsSold())),
                    MessageService.unparsed("money", formatNumber(summary.netMoney())),
                    MessageService.unparsed("tax", String.valueOf(summary.taxPercent()))
                );
            }
        }
    }

    public void updateOwnerNameIfChanged(String newName) {
        if (newName != null && !newName.isBlank() && !newName.equals(this.ownerName)) {
            this.ownerName = newName;
            publishChange(true);
        }
    }

    public void updateHunger(int nextHunger, boolean byMoney, @Nullable UUID sourceId) {
        JobSpec job = resolveJobSpec();
        int max = job != null ? job.levelConfig(level).maxHunger() : 100;
        int clamped = Math.max(0, Math.min(max, nextHunger));
        int delta = Math.max(0, clamped - this.hunger);
        this.hunger = clamped;
        publishChange(true);
        syncVisualAndAlertState(services.config().main(), compiledLevel);
        if (delta > 0) {
            services.dispatchEvent(new MinionFeedEvent(cachedSnapshot, delta, sourceId, byMoney));
        }
    }

    public int applyFeedPulse(int restoreAmount, UUID sourceMinionId) {
        JobSpec job = resolveJobSpec();
        int max = job != null ? job.levelConfig(level).maxHunger() : 100;
        if (hunger >= max || restoreAmount <= 0) {
            return 0;
        }
        int next = Math.min(max, hunger + restoreAmount);
        int gained = next - hunger;
        if (gained <= 0) {
            return 0;
        }
        this.hunger = next;
        publishChange(true);
        services.dispatchEvent(new MinionFeedEvent(cachedSnapshot, gained, sourceMinionId, false));
        services.appendLog(new MinionLogEntry(id, ownerId, sourceMinionId, "Feeder", MinionLogType.FEED, "+" + gained, System.currentTimeMillis()));
        return gained;
    }

    public void toggleWorking(UUID actorId, String actorName) {
        this.settings = settings.withWorking(!settings.working());
        publishChange(true);
        syncVisualAndAlertState(services.config().main(), resolveLevelSpec());
    }

    public void toggleHologram(UUID actorId, String actorName) {
        boolean next = !settings.hologramEnabled();
        this.settings = settings.withHologramEnabled(next);
        if (sceneNode != null) {
            sceneNode.setHologramEnabled(next);
            refreshHologram(false);
            services.syncHologramToggle(sceneNode);
            syncVisualAndAlertState(services.config().main(), resolveLevelSpec());
        }
        publishChange(false);
    }

    public void toggleParticle() {
        this.settings = settings.withParticleEnabled(!settings.particleEnabled());
        publishChange(false);
    }

    public void toggleStorage() {
        this.settings = settings.withStorageEnabled(!settings.storageEnabled());
        publishChange(false);
    }

    public void setParticle(@Nullable String particleType) {
        this.settings = settings.withSelectedParticle(particleType);
        publishChange(false);
    }

    public void rotateClockwise(UUID actorId, String actorName) {
        this.facing = facing.rotateClockwise();
        if (sceneNode != null) {
            sceneNode.setFacing(facing);
            List<PacketWrapper<?>> packets = new ArrayList<>(2);
            sceneNode.primary().appendRotationPackets(facing.yaw(), 0.0f, packets);
            services.sendNodeUpdatePackets(id, packets);
        }
        publishChange(false);
        log(actorId, actorName, MinionLogType.ROTATE, facing.name());
    }

    public void rename(UUID actorId, String actorName, String nextName) {
        String sanitized = nextName == null ? "" : nextName.trim();
        int maxLen = services.config().main().gameplay().maxNameLength();
        if (sanitized.length() > maxLen) {
            sanitized = sanitized.substring(0, maxLen);
        }
        if (sanitized.isEmpty()) {
            return;
        }
        this.customName = sanitized;
        publishChange(true);
        log(actorId, actorName, MinionLogType.RENAME, sanitized);
    }

    public void resetName(UUID actorId, String actorName) {
        JobSpec job = resolveJobSpec();
        String base = job != null ? job.customName() : customName;
        String resolved = base.replace("{player}", ownerName).replace("{owner}", ownerName);
        rename(actorId, actorName, resolved);
    }

    public void addTrusted(UUID actorId, String actorName, UUID trustedUuid, String targetName) {
        if (!trustedUuid.equals(ownerId) && trustedPlayers.add(trustedUuid)) {
            publishChange(false);
            log(actorId, actorName, MinionLogType.TRUST_ADD, targetName);
        }
    }

    public void removeTrusted(UUID actorId, String actorName, UUID trustedUuid, @Nullable String targetName) {
        if (trustedPlayers.remove(trustedUuid)) {
            publishChange(false);
            log(actorId, actorName, MinionLogType.TRUST_REMOVE, targetName != null ? targetName : trustedUuid.toString());
        }
    }

    public void linkChest(UUID actorId, String actorName, @Nullable BlockPos chestPos) {
        this.linkedChest = chestPos;
        publishChange(false);
        log(
            actorId,
            actorName,
            chestPos != null ? MinionLogType.LINK_CHEST : MinionLogType.UNLINK_CHEST,
            chestPos != null ? chestPos.world() + "@" + chestPos.x() + "," + chestPos.y() + "," + chestPos.z() : "UNLINKED"
        );
    }

    public int drainCollectedExp() {
        int amount = this.exp;
        if (amount <= 0) {
            return 0;
        }
        this.exp = 0;
        publishChange(true);
        return amount;
    }

    public List<ItemStack> takeStorageEntry(UUID entryId, int maxUnits) {
        if (maxUnits <= 0) {
            return List.of();
        }
        for (int i = 0; i < storage.size(); i++) {
            MinionStorageEntry entry = storage.get(i);
            if (!entry.entryId().equals(entryId)) {
                continue;
            }
            int take = Math.min(maxUnits, entry.amount());
            if (take <= 0) {
                return List.of();
            }
            int remaining = entry.amount() - take;
            if (remaining <= 0) {
                storage.remove(i);
            } else {
                storage.set(i, new MinionStorageEntry(entry.entryId(), entry.prototype(), remaining));
            }
            publishChange(true);
            return splitToVanillaStacks(entry.prototype(), take);
        }
        return List.of();
    }

    public List<ItemStack> takeAllStorage() {
        if (storage.isEmpty()) {
            return List.of();
        }
        List<ItemStack> out = new ArrayList<>();
        for (MinionStorageEntry entry : storage) {
            out.addAll(splitToVanillaStacks(entry.prototype(), entry.amount()));
        }
        storage.clear();
        publishChange(true);
        return out;
    }

    public void refundUnplacedItems(List<ItemStack> leftovers) {
        if (leftovers == null || leftovers.isEmpty()) {
            return;
        }
        int totalLeft = 0;
        for (ItemStack s : leftovers) {
            if (s != null && !s.getType().isAir() && s.getAmount() > 0) {
                totalLeft += s.getAmount();
            }
        }
        JobSpec job = resolveJobSpec();
        int cap = job != null ? job.levelConfig(level).maxStorage() : Integer.MAX_VALUE;
        insertIntoStorage(leftovers, Math.max(cap, totalStoredItems() + totalLeft));
        publishChange(true);
    }

    public int smeltStorage() {
        Map<Material, Material> smeltMap = services.config().smeltMap();
        if (storage.isEmpty() || smeltMap.isEmpty()) {
            return 0;
        }
        int smeltedCount = 0;
        List<MinionStorageEntry> rebuilt = new ArrayList<>(storage.size());
        for (MinionStorageEntry entry : storage) {
            Material result = smeltMap.get(entry.prototype().getType());
            if (result != null && result != entry.prototype().getType()) {
                smeltedCount += entry.amount();
                mergeEntry(rebuilt, new ItemStack(result, 1), entry.amount());
            } else {
                mergeEntry(rebuilt, entry.prototype(), entry.amount());
            }
        }
        if (smeltedCount > 0) {
            storage.clear();
            storage.addAll(rebuilt);
            publishChange(true);
        }
        return smeltedCount;
    }

    public int dropAllStorage(UUID actorId, String actorName) {
        if (storage.isEmpty()) {
            return 0;
        }
        int totalCount = 0;
        List<ItemStack> drops = new ArrayList<>(storage.size());
        for (MinionStorageEntry entry : storage) {
            totalCount += entry.amount();
            drops.addAll(splitToVanillaStacks(entry.prototype(), entry.amount()));
        }
        storage.clear();
        publishChange(true);
        syncVisualAndAlertState(services.config().main(), resolveLevelSpec());
        if (totalCount > 0) {
            log(actorId, actorName, MinionLogType.DROP, String.valueOf(totalCount));
            if (services.regionDispatcher() != null) {
                List<ItemStack> payload = List.copyOf(drops);
                JobSpec job = resolveJobSpec();
                long cooldownMs = job != null ? job.extras().collectorOverflowCooldownMs() : 10_000L;
                services.regionDispatcher().submitChunkTask(
                    position,
                    () -> RegionJobSupport.dropItemsAtPosition(position, payload, cooldownMs)
                );
            }
        }
        return totalCount;
    }

    public SellSummary sellSingleEntry(UUID entryId, UUID actorId, String actorName, OfflinePlayer seller) {
        if (storage.isEmpty()) {
            return SellSummary.EMPTY;
        }
        JobSpec job = resolveJobSpec();
        if (job == null) {
            return SellSummary.EMPTY;
        }
        JobSpec.JobLevelSpec lv = job.levelConfig(level);
        for (int i = 0; i < storage.size(); i++) {
            MinionStorageEntry entry = storage.get(i);
            if (!entry.entryId().equals(entryId)) {
                continue;
            }
            if (!job.isTargetAllowed(entry.prototype().getType().name())) {
                return SellSummary.EMPTY;
            }
            double unitPrice = services.worth().unitPrice(entry.prototype(), seller);
            if (unitPrice <= 0.0) {
                return SellSummary.EMPTY;
            }
            double gross = unitPrice * entry.amount();
            SellSummary summary = finalizeEconomySale(entry.amount(), gross, lv);
            if (summary.itemsSold() > 0) {
                storage.remove(i);
                publishChange(true);
                syncVisualAndAlertState(services.config().main(), lv);
                log(actorId, actorName, MinionLogType.SELL, summary.itemsSold() + " -> " + formatNumber(summary.netMoney()));
            }
            return summary;
        }
        return SellSummary.EMPTY;
    }

    public SellSummary sellAllStorage(UUID actorId, String actorName, OfflinePlayer seller) {
        if (storage.isEmpty()) {
            return SellSummary.EMPTY;
        }
        JobSpec job = resolveJobSpec();
        if (job == null) {
            return SellSummary.EMPTY;
        }
        JobSpec.JobLevelSpec lv = job.levelConfig(level);
        double gross = 0.0;
        int itemsSold = 0;
        List<MinionStorageEntry> kept = new ArrayList<>();

        for (MinionStorageEntry entry : storage) {
            if (!job.isTargetAllowed(entry.prototype().getType().name())) {
                kept.add(entry);
                continue;
            }
            double unitPrice = services.worth().unitPrice(entry.prototype(), seller);
            if (unitPrice > 0.0) {
                itemsSold += entry.amount();
                gross += unitPrice * entry.amount();
            } else {
                kept.add(entry);
            }
        }
        if (itemsSold <= 0 || gross <= 0.0) {
            return SellSummary.EMPTY;
        }

        storage.clear();
        storage.addAll(kept);
        SellSummary summary = finalizeEconomySale(itemsSold, gross, lv);
        if (summary.itemsSold() > 0) {
            publishChange(true);
            syncVisualAndAlertState(services.config().main(), lv);
            log(actorId, actorName, MinionLogType.SELL, summary.itemsSold() + " -> " + formatNumber(summary.netMoney()));
        }
        return summary;
    }

    public UpgradeResult upgrade(Player actorPlayer) {
        JobSpec job = resolveJobSpec();
        if (job == null) {
            return new UpgradeResult(false, "error-job-missing", level, 0.0);
        }
        JobSpec.JobLevelSpec next = job.nextLevelConfig(level);
        if (next == null) {
            return new UpgradeResult(false, "upgrade-max-level", level, 0.0);
        }
        double price = next.upgradePrice();
        if (price > 0.0) {
            if (!services.economy().isAvailable() || !services.economy().withdraw(actorPlayer, price)) {
                return new UpgradeResult(false, "upgrade-no-money", level, price);
            }
        }
        int previous = this.level;
        this.level = next.level();
        if (services.config().main().gameplay().refillHungerOnUpgrade()) {
            this.hunger = next.maxHunger();
        } else {
            this.hunger = Math.min(this.hunger, next.maxHunger());
        }
        recompileTickState(services.config());
        applyEquipmentToSceneNode();
        publishChange(true);
        syncVisualAndAlertState(services.config().main(), next);
        services.dispatchEvent(new MinionUpgradeEvent(actorPlayer, cachedSnapshot, previous, this.level, price));
        log(actorPlayer.getUniqueId(), actorPlayer.getName(), MinionLogType.UPGRADE, previous + " -> " + this.level);
        return new UpgradeResult(true, "minion-upgraded", this.level, price);
    }

    public void applySkin(UUID actorId, String actorName, @Nullable String nextSkinId) {
        this.skinId = nextSkinId;
        recompileTickState(services.config());
        resolveAndApplySceneAppearance();
        publishChange(false);
        log(actorId, actorName, MinionLogType.SKIN_CHANGE, nextSkinId != null ? nextSkinId : "DEFAULT");
    }

    public void refreshAppearanceOnReload() {
        JobSpec job = resolveJobSpec();
        if (job != null) {
            this.jobId = job.id();
        }
        resolveAndApplySceneAppearance();
        publishChange(false);
    }

    public MinionStorage.StoredMinion toStoredMinion() {
        return new MinionStorage.StoredMinion(
            id,
            ownerId,
            ownerName,
            jobId,
            customName,
            position,
            facing,
            level,
            stats,
            exp,
            hunger,
            skinId,
            linkedChest,
            settings,
            Set.copyOf(trustedPlayers),
            List.copyOf(storage),
            customToolBytes,
            lastWorkAt,
            List.copyOf(upgrades)
        );
    }

    public int totalStoredItems() {
        int sum = 0;
        for (MinionStorageEntry entry : storage) {
            sum += entry.amount();
        }
        return sum;
    }

    public int remainingStorageCapacity(JobSpec.JobLevelSpec lv) {
        return Math.max(0, lv.maxStorage() - totalStoredItems());
    }

    private List<ItemStack> sellDirectStacksReturningRemainder(List<ItemStack> stacks, JobSpec.JobLevelSpec lv) {
        OfflinePlayer seller = Bukkit.getServer() != null ? Bukkit.getOfflinePlayer(ownerId) : null;
        if (seller == null || !services.economy().isAvailable()) {
            return stacks;
        }
        double gross = 0.0;
        int itemsSold = 0;
        List<ItemStack> unsold = new ArrayList<>();
        for (ItemStack s : stacks) {
            if (s == null || s.getType() == Material.AIR || s.getAmount() <= 0) {
                continue;
            }
            double unit = services.worth().unitPrice(s, seller);
            if (unit > 0.0) {
                itemsSold += s.getAmount();
                gross += unit * s.getAmount();
            } else {
                unsold.add(s);
            }
        }
        if (itemsSold > 0 && gross > 0.0) {
            finalizeEconomySale(itemsSold, gross, lv);
        }
        return unsold;
    }

    private SellSummary finalizeEconomySale(int itemsSold, double gross, JobSpec.JobLevelSpec lv) {
        if (!services.economy().isAvailable() || Bukkit.getServer() == null) {
            return SellSummary.EMPTY;
        }
        OfflinePlayer seller = Bukkit.getOfflinePlayer(ownerId);
        double taxPct = Math.max(0.0, Math.min(100.0, lv.taxPercent()));
        double taxed = gross * (1.0 - (taxPct / 100.0));
        double net = taxed * Math.max(0.0, lv.sellMultiplier());
        if (net <= 0.0) {
            return SellSummary.EMPTY;
        }
        services.economy().deposit(seller, net);
        long windowMs = services.config().main().gameplay().salesWindowSeconds() * 1000L;
        salesTracker.record(System.currentTimeMillis(), windowMs, itemsSold, net);
        var notifier = services.sellNotifier();
        if (notifier != null) {
            notifier.recordSale(ownerId, itemsSold, net);
        }
        services.dispatchEvent(new MinionSellEvent(cachedSnapshot, itemsSold, gross, net, taxPct));
        return new SellSummary(itemsSold, gross, net, taxPct);
    }

    private StorageInsertResult insertIntoStorageWithOverflow(List<ItemStack> stacks, int maxItems) {
        int remainingSpace = Math.max(0, maxItems - totalStoredItems());
        int inserted = 0;
        List<ItemStack> overflow = new ArrayList<>();
        for (ItemStack stack : stacks) {
            if (stack == null || stack.getType() == Material.AIR || stack.getAmount() <= 0) {
                continue;
            }
            if (remainingSpace <= 0) {
                overflow.add(stack.clone());
                continue;
            }
            int add = Math.min(stack.getAmount(), remainingSpace);
            mergeEntry(storage, stack, add);
            inserted += add;
            remainingSpace -= add;
            if (add < stack.getAmount()) {
                ItemStack rem = stack.clone();
                rem.setAmount(stack.getAmount() - add);
                overflow.add(rem);
            }
        }
        return new StorageInsertResult(inserted, overflow);
    }

    private int insertIntoStorage(List<ItemStack> stacks, int maxItems) {
        return insertIntoStorageWithOverflow(stacks, maxItems).inserted();
    }

    private static void mergeEntry(List<MinionStorageEntry> list, ItemStack prototype, int addAmount) {
        if (addAmount <= 0) {
            return;
        }
        for (int i = 0; i < list.size(); i++) {
            MinionStorageEntry existing = list.get(i);
            if (existing.prototype().isSimilar(prototype)) {
                list.set(i, new MinionStorageEntry(existing.entryId(), existing.prototype(), existing.amount() + addAmount));
                return;
            }
        }
        ItemStack one = prototype.clone();
        one.setAmount(1);
        list.add(new MinionStorageEntry(UUID.randomUUID(), one, addAmount));
    }

    private static List<ItemStack> splitToVanillaStacks(ItemStack proto, int total) {
        int maxStack = Math.max(1, proto.getMaxStackSize());
        List<ItemStack> stacks = new ArrayList<>((total / maxStack) + 1);
        int rem = total;
        while (rem > 0) {
            int chunk = Math.min(rem, maxStack);
            ItemStack copy = proto.clone();
            copy.setAmount(chunk);
            stacks.add(copy);
            rem -= chunk;
        }
        return stacks;
    }

    private static List<ItemStack> applySmeltMapping(List<ItemStack> raw, Map<Material, Material> map) {
        if (map.isEmpty()) {
            return raw;
        }
        List<ItemStack> out = new ArrayList<>(raw.size());
        for (ItemStack s : raw) {
            Material dst = map.get(s.getType());
            if (dst != null && dst != s.getType()) {
                out.add(new ItemStack(dst, s.getAmount()));
            } else {
                out.add(s);
            }
        }
        return out;
    }

    private void applyVisualStateInitial() {
        if (sceneNode == null) {
            return;
        }
        MainConfig main = services.config().main();
        sceneNode.applyHologramSettings(main.hologram());
        sceneNode.configurePoseAndStyle(resolveAnimationStyle(), resolveRestingPose(), main.gameplay().visuals());
        if (entityIdAllocator != null && resolveDesiredModel() != sceneNode.modelType()) {
            sceneNode.replaceModelIfNeeded(resolveDesiredModel(), null, buildEquipmentPacketMap(), entityIdAllocator);
        } else {
            applyEquipmentToSceneNode();
        }
        syncVisualAndAlertState(main, resolveLevelSpec());
        refreshHologram(false);
        resolvePlayerSkinAsyncIfNeeded(resolveDesiredModel(), resolveDesiredSkinSource());
    }

    private void resolveAndApplySceneAppearance() {
        if (sceneNode == null || entityIdAllocator == null) {
            return;
        }
        MainConfig main = services.config().main();
        sceneNode.applyHologramSettings(main.hologram());
        sceneNode.configurePoseAndStyle(resolveAnimationStyle(), resolveRestingPose(), main.gameplay().visuals());

        EntityModelType nextType = resolveDesiredModel();
        SkinSource skinSource = resolveDesiredSkinSource();
        EnumMap<EquipmentSlot, com.github.retrooper.packetevents.protocol.item.ItemStack> eq = buildEquipmentPacketMap();
        UserProfile profile = nextType == EntityModelType.PLAYER && services.skinService() != null
            ? services.skinService().buildUserProfile(
                sceneNode.primary().uuid(),
                services.skinService().resolveInstant(skinSource, ownerId, ownerName)
            )
            : null;

        int oldPrimaryId = sceneNode.primary().entityId();
        boolean swapped = sceneNode.replaceModelIfNeeded(nextType, profile, eq, entityIdAllocator);
        if (swapped) {
            PacketInteractionRouter router = services.interactionRouter();
            if (router != null) {
                router.unregisterAll(oldPrimaryId);
                router.registerEntity(sceneNode.primary().entityId(), id);
            }
            services.syncModelReplacement(sceneNode, oldPrimaryId, shard);
        } else {
            flushDirtyNodePackets();
        }
        services.syncHologramToggle(sceneNode);
        syncVisualAndAlertState(main, resolveLevelSpec());
        refreshHologram(false);
        resolvePlayerSkinAsyncIfNeeded(nextType, skinSource);
    }

    private void syncVisualAndAlertState(MainConfig main, @Nullable JobSpec.JobLevelSpec lv) {
        if (sceneNode == null) {
            return;
        }
        MinionSceneNode.VisualState nextState;
        if (!settings.working()) {
            nextState = MinionSceneNode.VisualState.PAUSED;
        } else if (!main.gameplay().disableHunger() && hunger <= 0) {
            nextState = MinionSceneNode.VisualState.HUNGRY;
        } else if (lv != null
            && strategy.requiresAvailableStorage()
            && !lv.autoSell()
            && settings.storageEnabled()
            && linkedChest == null
            && remainingStorageCapacity(lv) <= 0
            && main.gameplay().overflowPolicy() == MainConfig.OverflowPolicy.PAUSE) {
            nextState = MinionSceneNode.VisualState.STORAGE_FULL;
        } else {
            nextState = MinionSceneNode.VisualState.WORKING;
        }

        boolean alertToggled = sceneNode.updateVisualAndAlertState(nextState, main.hologram(), services.itemFactory());
        this.lastVisualState = nextState;
        flushDirtyNodePackets();
        if (alertToggled) {
            services.syncAlertIconToggle(sceneNode);
        } else if (sceneNode.isAlertIconVisible()) {
            services.refreshHologramViewers(sceneNode);
        }
    }

    private @Nullable JobSpec.JobLevelSpec resolveLevelSpec() {
        JobSpec job = resolveJobSpec();
        return job != null ? job.levelConfig(level) : null;
    }

    private AnimationStyle resolveAnimationStyle() {
        if (skinId != null) {
            SkinsConfig.SkinEntry skin = services.config().skinEntries().get(skinId.toLowerCase(Locale.ROOT));
            if (skin != null && skin.animationStyle() != null && !skin.animationStyle().isBlank()) {
                try {
                    return AnimationStyle.valueOf(skin.animationStyle().trim().toUpperCase(Locale.ROOT).replace('-', '_'));
                } catch (IllegalArgumentException ignored) {
                }
            }
        }
        JobSpec job = resolveJobSpec();
        return job != null ? job.animationStyle() : AnimationStyle.SWING;
    }

    private @Nullable MinionPoseSpec resolveRestingPose() {
        if (skinId != null) {
            SkinsConfig.SkinEntry skin = services.config().skinEntries().get(skinId.toLowerCase(Locale.ROOT));
            if (skin != null && skin.pose() != null) {
                return skin.pose();
            }
        }
        JobSpec job = resolveJobSpec();
        return job != null ? job.restingPose() : null;
    }

    private void resolvePlayerSkinAsyncIfNeeded(EntityModelType modelType, @Nullable SkinSource source) {
        if (modelType != EntityModelType.PLAYER || source == null || services.skinService() == null || sceneNode == null) {
            return;
        }
        SkinService.ResolvedSkin instant = services.skinService().resolveInstant(source, ownerId, ownerName);
        if (instant != null) {
            sceneNode.primary().setPlayerProfile(services.skinService().buildUserProfile(sceneNode.primary().uuid(), instant));
            return;
        }
        services.skinService().resolveAsync(source, ownerId, ownerName).thenAccept(opt -> {
            if (opt.isEmpty()) {
                return;
            }
            shard.execute(() -> {
                if (sceneNode.modelType() != EntityModelType.PLAYER) {
                    return;
                }
                int oldId = sceneNode.primary().entityId();
                UserProfile resolvedProfile = services.skinService().buildUserProfile(sceneNode.primary().uuid(), opt.get());
                sceneNode.primary().setPlayerProfile(resolvedProfile);
                services.syncModelReplacement(sceneNode, oldId, shard);
            });
        });
    }

    private void applyEquipmentToSceneNode() {
        if (sceneNode == null) {
            return;
        }
        sceneNode.primary().setEquipmentMap(buildEquipmentPacketMap());
        flushDirtyNodePackets();
    }

    private EnumMap<EquipmentSlot, com.github.retrooper.packetevents.protocol.item.ItemStack> buildEquipmentPacketMap() {
        EnumMap<EquipmentSlot, com.github.retrooper.packetevents.protocol.item.ItemStack> map = new EnumMap<>(EquipmentSlot.class);
        ItemFactory factory = services.itemFactory();
        JobSpec job = resolveJobSpec();
        if (factory == null || job == null) {
            return map;
        }

        MinionSkinSpec skin = skinId != null ? services.config().skins().get(skinId.toLowerCase()) : null;
        JobSpec.ArmorSpec baseArmor = job.armor();
        JobSpec.JobLevelSpec lv = job.levelConfig(level);

        ItemTemplateSpec helmet = skin != null && skin.helmet() != null ? skin.helmet() : baseArmor.helmet();
        ItemTemplateSpec chest = skin != null && skin.chestplate() != null ? skin.chestplate() : baseArmor.chestplate();
        ItemTemplateSpec legs = skin != null && skin.leggings() != null ? skin.leggings() : baseArmor.leggings();
        ItemTemplateSpec boots = skin != null && skin.boots() != null ? skin.boots() : baseArmor.boots();

        EntityModelType targetModel = resolveDesiredModel();
        if (targetModel == EntityModelType.ARMOR_STAND) {
            putEquip(map, EquipmentSlot.HELMET, factory.buildPacketItem(helmet, ownerId, ownerName));
        }
        putEquip(map, EquipmentSlot.CHEST_PLATE, factory.buildPacketItem(chest, ownerId, ownerName));
        putEquip(map, EquipmentSlot.LEGGINGS, factory.buildPacketItem(legs, ownerId, ownerName));
        putEquip(map, EquipmentSlot.BOOTS, factory.buildPacketItem(boots, ownerId, ownerName));
        ItemStack customHand = services.config().main().gameplay().tools().enabled()
            ? this.cachedCustomTool
            : null;
        if (customHand != null && !customHand.getType().isAir()) {
            putEquip(map, EquipmentSlot.MAIN_HAND, SpigotConversionUtil.fromBukkitItemStack(customHand));
        } else {
            putEquip(map, EquipmentSlot.MAIN_HAND, factory.buildPacketItem(lv.handTool(), ownerId, ownerName));
        }
        return map;
    }

    private static void putEquip(
        EnumMap<EquipmentSlot, com.github.retrooper.packetevents.protocol.item.ItemStack> map,
        EquipmentSlot slot,
        @Nullable com.github.retrooper.packetevents.protocol.item.ItemStack item
    ) {
        if (item != null && item != com.github.retrooper.packetevents.protocol.item.ItemStack.EMPTY) {
            map.put(slot, item);
        }
    }

    private EntityModelType resolveDesiredModel() {
        if (skinId != null) {
            MinionSkinSpec skin = services.config().skins().get(skinId.toLowerCase());
            if (skin != null) {
                return skin.modelType();
            }
        }
        JobSpec job = resolveJobSpec();
        return job != null ? job.modelType() : EntityModelType.ARMOR_STAND;
    }

    private @Nullable SkinSource resolveDesiredSkinSource() {
        if (skinId != null) {
            MinionSkinSpec skin = services.config().skins().get(skinId.toLowerCase());
            if (skin != null && skin.modelType() == EntityModelType.PLAYER) {
                return skin.playerSkin();
            }
        }
        JobSpec job = resolveJobSpec();
        return job != null ? job.playerSkin() : null;
    }

    private void refreshHologram(boolean skipSendIfClean) {
        if (sceneNode == null) {
            return;
        }
        MainConfig.HologramSettings holoCfg = services.config().main().hologram();
        sceneNode.applyHologramSettings(holoCfg);
        if (!settings.hologramEnabled() || !holoCfg.enabled()) {
            return;
        }
        JobSpec job = resolveJobSpec();
        JobSpec.JobLevelSpec lv = job != null ? job.levelConfig(level) : null;
        int maxHunger = lv != null ? lv.maxHunger() : 100;
        int maxStorage = lv != null ? lv.maxStorage() : 64;
        String statusText = cachedStatusLabel();

        String joined = String.join("<newline>", holoCfg.lines());
        Component rendered = services.config().messages().deserialize(
            joined,
            MessageService.unparsed("name", customName),
            MessageService.unparsed("owner", ownerName),
            MessageService.unparsed("job", job != null ? job.translatedName() : jobId),
            MessageService.unparsed("level", String.valueOf(level)),
            MessageService.parsed("status", statusText),
            MessageService.unparsed("hunger", String.valueOf(hunger)),
            MessageService.unparsed("max_hunger", String.valueOf(maxHunger)),
            MessageService.unparsed("items", String.valueOf(totalStoredItems())),
            MessageService.unparsed("max_items", String.valueOf(maxStorage)),
            MessageService.unparsed("stat", String.valueOf(stats))
        );
        sceneNode.setBaseHologramText(rendered);
        if (!skipSendIfClean) {
            services.refreshHologramViewers(sceneNode);
        }
    }

    private String cachedStatusLabel() {
        var labels = services.config().messages().labels();
        if (!settings.working()) {
            return labels.statusPaused();
        }
        if (!services.config().main().gameplay().disableHunger() && hunger <= 0) {
            return labels.statusHungry();
        }
        return labels.statusWorking();
    }

    private void flushDirtyNodePackets() {
        if (sceneNode == null || !sceneNode.primary().hasPendingDirty()) {
            return;
        }
        List<PacketWrapper<?>> packets = new ArrayList<>(2);
        sceneNode.primary().appendDirtyPackets(packets);
        if (!packets.isEmpty()) {
            services.sendNodeUpdatePackets(id, packets);
        }
    }

    private void publishChange(boolean refreshHolo) {
        this.revision++;
        MinionSnapshot snap = buildSnapshot();
        this.cachedSnapshot = snap;
        services.markDirty(id);
        if (refreshHolo) {
            refreshHologram(false);
        }
        if (!snapshotListeners.isEmpty()) {
            for (Consumer<MinionSnapshot> listener : snapshotListeners) {
                try {
                    listener.accept(snap);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private MinionSnapshot buildSnapshot() {
        JobSpec job = resolveJobSpec();
        JobSpec.JobLevelSpec lv = job != null ? job.levelConfig(level) : null;
        int maxHunger = lv != null ? lv.maxHunger() : 100;
        int maxStorage = lv != null ? lv.maxStorage() : 64;
        return new MinionSnapshot(
            id,
            ownerId,
            ownerName,
            jobId,
            customName,
            position,
            facing,
            level,
            stats,
            exp,
            hunger,
            maxHunger,
            skinId,
            Set.copyOf(trustedPlayers),
            linkedChest,
            settings,
            List.copyOf(storage),
            maxStorage,
            totalStoredItems(),
            revision,
            customToolBytes,
            lastWorkAt,
            List.copyOf(upgrades)
        );
    }

    private @Nullable JobSpec resolveJobSpec() {
        return services.config().job(jobId);
    }

    private void log(UUID actorId, String actorName, MinionLogType type, String detail) {
        if (!services.config().main().gameplay().enableAuditLogs()) {
            return;
        }
        services.appendLog(new MinionLogEntry(id, ownerId, actorId, actorName, type, detail, System.currentTimeMillis()));
    }

    private String formatNumber(double value) {
        if (services.config().main().gameplay().compactNumberFormat()) {
            return NumberFormatUtil.formatCompact(value);
        }
        return NumberFormatUtil.formatStandard(value, services.config().main().gameplay().numberFormat());
    }
}
