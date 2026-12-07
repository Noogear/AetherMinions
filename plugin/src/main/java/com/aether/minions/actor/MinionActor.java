package com.aether.minions.actor;

import com.aether.item.GuiItemSpec;
import com.aether.minions.api.appearance.MinionSkinSpec;
import com.aether.hook.skin.SkinSource;
import com.aether.minions.api.event.MinionFeedEvent;
import com.aether.minions.api.event.MinionSellEvent;
import com.aether.minions.api.event.MinionUpgradeEvent;
import com.aether.minions.api.event.MinionWorkCompleteEvent;
import com.aether.runtime.spatial.BlockPos;
import com.aether.minions.api.model.EntityModelType;
import com.aether.minions.api.model.MinionFacing;
import com.aether.minions.api.model.MinionLogEntry;
import com.aether.minions.api.model.MinionLogType;
import com.aether.minions.api.model.MinionSettings;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.api.model.MinionStorageEntry;
import com.aether.minions.api.model.MinionUpgradeEntry;
import com.aether.minions.job.ToolSupport;
import com.aether.common.metrics.SlidingWindowCounter;
import com.aether.common.format.NumberFormatUtil;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import com.aether.packet.PacketItemFactory;
import com.aether.hook.skin.SkinService;
import com.aether.minions.config.JobBehaviorSpec;
import com.aether.minions.config.JobSpec;
import com.aether.minions.hook.MachineDeposits;
import com.aether.minions.config.MainConfig;
import com.aether.config.paper.MessageBundle;
import com.aether.minions.config.MinionPoseSpec;
import com.aether.minions.config.PluginConfig;
import com.aether.minions.job.JobServices;
import com.aether.minions.job.JobStrategy;
import com.aether.minions.job.RegionJobSupport;
import com.aether.minions.job.UpgradeModuleService;
import com.aether.packet.EntityIdAllocator;
import com.aether.minions.packet.MinionSceneNode;
import com.aether.packet.PacketInteractionRouter;
import com.aether.loop.ShardedEventLoop;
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

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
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

    private final MinionStorageAndEconomyOps storageOps = new MinionStorageAndEconomyOps(this);
    private final MinionVisualController visuals = new MinionVisualController(this);

    public record StorageInsertResult(int inserted, List<ItemStack> overflow) {
    }

    public record UpgradeResult(boolean success, String messageKey, int newLevel, double paid) {
    }

    public record SellSummary(int itemsSold, double grossMoney, double netMoney, double taxPercent, boolean reviewRequired) {
        public static final SellSummary EMPTY = new SellSummary(0, 0.0, 0.0, 0.0, false);
        public static final SellSummary REVIEW = new SellSummary(0, 0.0, 0.0, 0.0, true);
        public SellSummary(int itemsSold, double grossMoney, double netMoney, double taxPercent) {
            this(itemsSold, grossMoney, netMoney, taxPercent, false);
        }
    }

    final UUID id;
    final UUID ownerId;
    final ShardedEventLoop shard;
    final JobServices services;
    final @Nullable EntityIdAllocator entityIdAllocator;
    final @Nullable MinionSceneNode sceneNode;
    final CopyOnWriteArrayList<Consumer<MinionSnapshot>> snapshotListeners = new CopyOnWriteArrayList<>();
    final AtomicBoolean regionJobInFlight = new AtomicBoolean(false);

    String ownerName;
    String jobId;
    JobStrategy strategy;
    String customName;
    final BlockPos position;
    MinionFacing facing;
    int level;
    long stats;
    int exp;
    int hunger;
    @Nullable String skinId;
    @Nullable BlockPos linkedChest;
    MinionSettings settings;
    final Set<UUID> trustedPlayers = new LinkedHashSet<>();
    final List<MinionStorageEntry> storage = new ArrayList<>();
    final List<MinionStorageEntry> recoveryEscrow = new ArrayList<>();
    final List<MinionStorageEntry> reviewEscrow = new ArrayList<>();
    final List<MinionUpgradeEntry> upgrades = new ArrayList<>();
    final SlidingWindowCounter salesTracker = new SlidingWindowCounter();
    static final int FLAG_COMPACTOR = 1;
    static final int FLAG_AUTO_SMELTER = 1 << 1;
    static final int FLAG_AUTO_SELLER = 1 << 2;
    static final int FLAG_RANGE_EXPANDER = 1 << 3;

    @Nullable byte[] customToolBytes;
    volatile @Nullable ItemStack cachedCustomTool;
    long lastWorkAt;
    public static final com.aether.runtime.tx.TransactionGate TRANSACTIONS = new com.aether.runtime.tx.TransactionGate();
    private volatile boolean salePaused;
    private long nextSaleAttemptMs;
    private long saleRetryGeneration;
    private long lastSaleNoticeMs;
    private int saleFailures;
    @Nullable String saleStatusKey;
    private volatile long linkedChestUnsellableRev = -1L;
    private volatile long linkedChestUnsellableConfigRev = -1L;
    int batchMutationDepth = 0;
    boolean pendingSnapshotDirty = false;
    boolean pendingHoloDirty = false;
    int pendingDirtyMask = 0;
    volatile boolean dormant = false;

    // Event-driven compiled tick state (zero per-tick NBT deserialization, zero map/list scans)
    boolean toolSupported;
    long compiledConfigRev = -1L;
    @Nullable JobSpec compiledJob;
    @Nullable JobSpec.JobLevelSpec compiledLevel;
    int compiledUpgradeFlags = 0;
    long nextFuelExpiryMs = Long.MAX_VALUE;
    int compiledEffectiveInterval = 40;
    int compiledMaxStorage = 64;
    double compiledStorageMultiplier = 1.0;
    double compiledHungerCostMultiplier = 1.0;
    int compiledWaterRescanTicks = 200;
    boolean compiledToolBlocked = false;

    long revision = 1L;
    volatile MinionSnapshot cachedSnapshot;
    volatile boolean cachedHasWater = true;
    volatile boolean waterScanned = false;

    int actionTicks;
    int moveTicks;
    int talkTicks;
    int holoRefreshTicks;
    int waterRescanTicks;
    int animStep;
    int activeTalkTicksRemaining;
    int focusHoldTicksRemaining;
    MinionSceneNode.VisualState lastVisualState = MinionSceneNode.VisualState.WORKING;

    public MinionActor(
        MinionStorage.StoredMinion stored,
        JobStrategy strategy,
        ShardedEventLoop shard,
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
            this.storageOps.rebuildStorageIndex();
        }
        this.recoveryEscrow.addAll(stored.recoveryEscrow());
        this.reviewEscrow.addAll(stored.reviewEscrow());
        this.toolSupported = false;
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

    public UUID id() { return id; }

    public UUID ownerId() {
        return ownerId;
    }

    public ShardedEventLoop shard() {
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
            services.markDirty(id, MinionStorage.DIRTY_CORE);
        }
        services.onActorDormancyChanged(id, dormant);
    }

    public void wakeFromDormancy() {
        if (this.dormant) {
            setDormant(false);
        }
    }

    int consumePendingDirtyMask() {
        int mask = this.pendingDirtyMask;
        this.pendingDirtyMask = 0;
        return mask == 0 ? MinionStorage.DIRTY_CORE : mask;
    }

    public int effectiveMaxStorage() {
        return compiledMaxStorage;
    }

    boolean hasAutoCompactFlag() {
        return (compiledUpgradeFlags & FLAG_COMPACTOR) != 0;
    }

    boolean hasAutoSmeltFlag() {
        return (compiledUpgradeFlags & FLAG_AUTO_SMELTER) != 0;
    }

    boolean hasAutoSellFlag() {
        return (compiledUpgradeFlags & FLAG_AUTO_SELLER) != 0;
    }

    public long lastWorkAt() {
        return lastWorkAt;
    }

    public void touchLastWorkAt(long timestampMs) {
        if (timestampMs > this.lastWorkAt) {
            this.lastWorkAt = timestampMs;
        }
    }

    public SlidingWindowCounter salesTracker() {
        return salesTracker;
    }

    public double recentSalesRevenue() {
        long windowMs = services.config().main().gameplay().salesWindowSeconds() * 1000L;
        return salesTracker.snapshot(System.currentTimeMillis(), windowMs).valueDouble();
    }

    public long recentSalesItems() {
        long windowMs = services.config().main().gameplay().salesWindowSeconds() * 1000L;
        return salesTracker.snapshot(System.currentTimeMillis(), windowMs).count();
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
        publishChange(true, MinionStorage.DIRTY_CORE);
        syncVisualAndAlertState(services.config().main(), resolveLevelSpec());
        wakeFromDormancy();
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

    void recompileTickState(PluginConfig cfg) {
        this.compiledConfigRev = cfg.revision();
        this.compiledJob = cfg.job(jobId);
        this.compiledLevel = compiledJob != null ? compiledJob.levelConfig(level) : null;
        MainConfig.ToolSettings toolCfg = cfg.main().gameplay().tools();
        this.toolSupported = ToolSupport.supportsTool(compiledJob, toolCfg);

        int flags = 0;
        long earliestExpiry = Long.MAX_VALUE;
        double moduleSpeedMul = 1.0;
        double moduleStorageMul = 1.0;
        double moduleHungerMul = 1.0;
        long now = System.currentTimeMillis();
        for (int i = 0, n = upgrades.size(); i < n; i++) {
            MinionUpgradeEntry u = upgrades.get(i);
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
        this.compiledStorageMultiplier = moduleStorageMul;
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
            && ((toolCfg.requirePlayerTool() && cachedCustomTool == null)
                || ToolSupport.isDepletedForWork(cachedCustomTool, toolCfg));

        int baseInterval = compiledLevel != null ? compiledLevel.actionIntervalTicks() : 40;
        double toolSpeedMul = ToolSupport.speedMultiplier(strategy.id(), cachedCustomTool, toolCfg);
        int minInterval = Math.max(1, cfg.main().gameplay().minActionIntervalTicks());
        this.compiledEffectiveInterval = Math.max(minInterval, (int) Math.round(baseInterval * toolSpeedMul * moduleSpeedMul));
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
        publishChange(true, MinionStorage.DIRTY_CORE | MinionStorage.DIRTY_UPGRADES);
        wakeFromDormancy();
        log(actorId, actorName, MinionLogType.UPGRADE_EQUIP, next.moduleId() + "@" + next.slotIndex());
        return previous;
    }

    public @Nullable MinionUpgradeEntry removeUpgrade(UUID actorId, String actorName, int slotIndex) {
        for (int i = 0; i < upgrades.size(); i++) {
            if (upgrades.get(i).slotIndex() == slotIndex) {
                MinionUpgradeEntry removed = upgrades.remove(i);
                recompileTickState(services.config());
                publishChange(true, MinionStorage.DIRTY_CORE | MinionStorage.DIRTY_UPGRADES);
                wakeFromDormancy();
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

    public int applyOfflineCatchup(int cycles, int hungerConsumed, List<ItemStack> producedDrops, int expGained) {
        if (recoveryRequired() || cycles <= 0 && producedDrops.isEmpty()) {
            this.lastWorkAt = System.currentTimeMillis();
            return 0;
        }
        JobSpec job = resolveJobSpec();
        JobSpec.JobLevelSpec lv = job != null ? job.levelConfig(level) : null;
        int maxStorage = effectiveMaxStorage();
        if (hungerConsumed > 0) {
            this.hunger = Math.max(0, this.hunger - hungerConsumed);
        }
        this.stats += Math.max(0, cycles);
        this.exp += Math.max(0, expGained);
        int inserted = 0;
        if (!producedDrops.isEmpty()) {
            StorageInsertResult res = insertIntoStorageWithOverflow(producedDrops, maxStorage);
            inserted += res.inserted();
        }
        this.lastWorkAt = System.currentTimeMillis();
        publishChange(true, inserted > 0 ? (MinionStorage.DIRTY_CORE | MinionStorage.DIRTY_STORAGE) : MinionStorage.DIRTY_CORE);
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
            if (waterRescanTicks >= compiledWaterRescanTicks) {
                waterRescanTicks = 0;
                waterScanned = false;
            }
        }

        boolean canSleep = main.performance().enableDormancy()
            && animStep == 0 && activeTalkTicksRemaining == 0 && focusHoldTicksRemaining == 0;

        if (!settings.working() || recoveryRequired()) {
            if (canSleep) setDormant(true);
            return;
        }
        if (nextFuelExpiryMs != Long.MAX_VALUE) {
            long now = System.currentTimeMillis();
            if (now >= nextFuelExpiryMs) {
                if (upgrades.removeIf(u -> u.isExpired(now))) {
                    recompileTickState(cfg);
                    publishChange(false, MinionStorage.DIRTY_CORE | MinionStorage.DIRTY_UPGRADES);
                }
            }
        }
        if (main.gameplay().requireOwnerOnlineToWork() && !services.isOwnerOnline(ownerId)) {
            if (canSleep && !services.hasEntityViewers(id)) setDormant(true);
            return;
        }
        if (!services.isChunkLoaded(position)) {
            if (canSleep) setDormant(true);
            return;
        }
        if (!main.gameplay().disableHunger() && hunger <= 0) {
            if (canSleep && !services.hasEntityViewers(id)) setDormant(true);
            return;
        }
        if (compiledToolBlocked) {
            if (canSleep && !services.hasEntityViewers(id)) setDormant(true);
            return;
        }

        advanceIdleHeadLook(main, lv);
        advanceTalkTrigger(main, lv);

        actionTicks++;
        if (actionTicks >= compiledEffectiveInterval) {
            actionTicks = 0;
            boolean blockedByFullStorage = strategy.requiresAvailableStorage()
                && !lv.autoSell()
                && !hasAutoSellFlag()
                && settings.storageEnabled()
                && linkedChest == null
                && remainingStorageCapacity(lv) <= 0
                && main.gameplay().overflowPolicy() == MainConfig.OverflowPolicy.PAUSE;
            if (blockedByFullStorage) {
                return;
            }
            if (!main.gameplay().disableArmAnimation() && services.hasEntityViewers(id)) {
                this.animStep = 1;
            }
            strategy.executeAsyncTick(this, job, lv, cachedSnapshot, services);
        }
    }

    void advanceArmAnimation(boolean disabled) {
        if (disabled || sceneNode == null || animStep <= 0) {
            return;
        }
        if (!services.hasEntityViewers(id)) {
            animStep = 0;
            sceneNode.applyArmAnimationStep(0);
            sceneNode.primary().clearDirtyFlags();
            return;
        }
        int totalSteps = sceneNode.animationDurationTicks();
        if (totalSteps <= 0) {
            animStep = 0;
            return;
        }
        PacketWrapper<?> swingPacket = sceneNode.applyArmAnimationStep(animStep);
        if (swingPacket != null) {
            services.sendNodeUpdatePackets(id, List.of(swingPacket));
        } else {
            flushDirtyNodePackets();
        }
        animStep++;
        if (animStep > totalSteps) {
            animStep = 0;
            PacketWrapper<?> resetPacket = sceneNode.applyArmAnimationStep(0);
            if (resetPacket != null) {
                services.sendNodeUpdatePackets(id, List.of(resetPacket));
            } else {
                flushDirtyNodePackets();
            }
        }
    }

    void advanceFocusLookReturn() {
        if (focusHoldTicksRemaining <= 0) {
            return;
        }
        focusHoldTicksRemaining--;
        if (focusHoldTicksRemaining == 0 && sceneNode != null) {
            if (!services.hasEntityViewers(id)) {
                return;
            }
            List<PacketWrapper<?>> reset = sceneNode.buildResetFacingPackets();
            if (!reset.isEmpty()) {
                services.sendNodeUpdatePackets(id, reset);
            }
        }
    }

    void advanceTalkOverlay() {
        if (activeTalkTicksRemaining <= 0) {
            return;
        }
        activeTalkTicksRemaining--;
        if (activeTalkTicksRemaining == 0 && sceneNode != null) {
            sceneNode.setTalkOverlay(null);
            services.refreshHologramViewers(sceneNode);
        }
    }

    void advanceIdleHeadLook(MainConfig main, JobSpec.JobLevelSpec lv) {
        boolean idleLookAllowed = compiledJob != null ? compiledJob.allowsIdleHeadLook() : strategy.allowsIdleHeadLook();
        if (focusHoldTicksRemaining > 0 || !idleLookAllowed || sceneNode == null || !services.hasEntityViewers(id)) {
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
            sceneNode.primary().appendRotationPackets(look.yaw(), 0.0f, rot);
            services.sendNodeUpdatePackets(id, rot);
        }
    }

    void advanceTalkTrigger(MainConfig main, JobSpec.JobLevelSpec lv) {
        if (main.gameplay().disableTalk() || sceneNode == null || !settings.hologramEnabled()
            || !main.hologram().enabled() || !services.hasHologramViewers(id)) {
            return;
        }
        talkTicks++;
        if (talkTicks < lv.talkIntervalTicks()) {
            return;
        }
        talkTicks = 0;
        List<String> lines = services.config().messages().list("talk-lines");
        if (lines.isEmpty()) {
            return;
        }
        String raw = lines.get(ThreadLocalRandom.current().nextInt(lines.size()));
        Component rendered = services.config().messages().deserialize(
            raw,
            MessageBundle.unparsed("owner", ownerName),
            MessageBundle.unparsed("name", customName),
            MessageBundle.unparsed("stat", String.valueOf(stats))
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
        List<ItemStack> finalDrops = outcome.drops();
        beginMutationBatch();
        try {

        int baseHungerCost = job.resolveHungerCost(main.gameplay().hungerCostPerCycle());
        int hungerCost = (int) Math.round(baseHungerCost * compiledHungerCostMultiplier);
        int dirtyBits = MinionStorage.DIRTY_CORE;
        if (outcome.consumeHunger() && !main.gameplay().disableHunger() && hunger > 0 && hungerCost > 0) {
            hunger = Math.max(0, hunger - hungerCost);
            changed = true;
        }
        if (outcome.workCount() > 0) {
            stats += outcome.workCount();
            this.lastWorkAt = System.currentTimeMillis();
            changed = true;
            MainConfig.ToolSettings toolCfg = main.gameplay().tools();
            if (toolCfg.enabled() && toolCfg.consumeDurability() && customToolBytes != null
                && ToolSupport.supportsTool(job, toolCfg)) {
                ItemStack currentTool = this.cachedCustomTool;
                ToolSupport.DurabilityOutcome dmg = ToolSupport.consumeDurability(
                    currentTool, outcome.workCount(), this.exp, toolCfg
                );
                boolean accepted = !dmg.changed()
                    || !(services instanceof com.aether.minions.runtime.MinionRuntime runtime)
                    || runtime.syncToolWear(id, currentTool, dmg.updatedTool());
                if (accepted && dmg.expConsumed() > 0) {
                    this.exp = Math.max(0, this.exp - dmg.expConsumed());
                }
                if (accepted && dmg.changed()) {
                    this.cachedCustomTool = dmg.updatedTool();
                    this.customToolBytes = ToolSupport.serializeTool(dmg.updatedTool());
                    recompileTickState(services.config());
                    // Skip redundant equipment broadcast on routine durability wear unless broken
                    if (dmg.status() == ToolSupport.DurabilityStatus.BROKEN) {
                        applyEquipmentToSceneNode();
                    }
                    if (dmg.status() == ToolSupport.DurabilityStatus.PAUSED_LOW_DURABILITY) {
                        this.settings = this.settings.withWorking(false);
                        log(id, customName, MinionLogType.TOOL_BREAK, "PAUSED_LOW_DURABILITY");
                        services.notifyOwner(ownerId, "tool.paused-durability", MessageBundle.unparsed("name", customName));
                    } else if (dmg.status() == ToolSupport.DurabilityStatus.BROKEN) {
                        log(id, customName, MinionLogType.TOOL_BREAK, "BROKEN");
                        services.notifyOwner(ownerId, "tool.broken", MessageBundle.unparsed("name", customName));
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
            services.notifyOwner(ownerId, "chest.invalidated", MessageBundle.unparsed("name", customName));
        }

        if (outcome.preSoldCount() > 0 && outcome.preSoldGross() > 0.0) {
            finalizeEconomySale(outcome.preSoldCount(), outcome.preSoldGross(), lv).thenAccept(summary -> {
                if (summary.itemsSold() == 0) recoverUnsoldItems(outcome.preSaleItems(), summary.reviewRequired());
            });
        }

        if (!finalDrops.isEmpty()) {
            boolean effectiveAutoSmelt = lv.autoSmelt() || hasAutoSmeltFlag();
            if (effectiveAutoSmelt && (!outcome.dropsPreProcessed() || !main.gameplay().smeltBeforeChest())) {
                finalDrops = RegionJobSupport.applySmeltMapping(finalDrops, services.config().smeltMap());
            }
            boolean effectiveAutoSell = lv.autoSell() || hasAutoSellFlag();
            if (effectiveAutoSell && (!outcome.dropsPreProcessed() || !main.gameplay().sellBeforeChest())) {
                storageOps.sellDirectStacksReturningRemainder(finalDrops, lv).thenAccept(unplaced -> {
                    if (storeDrops(unplaced, main, job, lv)) {
                        publishChange(true, MinionStorage.DIRTY_CORE | MinionStorage.DIRTY_STORAGE);
                        syncVisualAndAlertState(main, lv);
                    }
                });
            } else if (storeDrops(finalDrops, main, job, lv)) {
                changed = true;
                dirtyBits |= MinionStorage.DIRTY_STORAGE;
            }
        }

        boolean trackLook = compiledJob != null ? compiledJob.allowsIdleHeadLook() : strategy.allowsIdleHeadLook();
        if (outcome.focusPoint() != null
            && sceneNode != null
            && main.gameplay().visuals().targetLookTracking()
            && trackLook
            && services.hasEntityViewers(id)) {
            List<PacketWrapper<?>> look = sceneNode.buildLookAtPackets(outcome.focusPoint());
            if (!look.isEmpty()) {
                services.sendNodeUpdatePackets(id, look);
                this.focusHoldTicksRemaining = main.gameplay().visuals().focusLookHoldTicks();
            }
        }

        if (!outcome.effectPoints().isEmpty() && settings.particleEnabled() && services.hasEntityViewers(id)) {
            JobSpec.ParticleSpec ps = lv.appearance().particle();
            String selected = settings.selectedParticle() != null ? settings.selectedParticle() : ps.type();
            if (ThreadLocalRandom.current().nextDouble(100.0) <= ps.chancePercent()) {
                services.emitParticles(id, selected, outcome.effectPoints(), ps.count());
            }
        }

        if (changed) {
            publishChange(true, dirtyBits);
            syncVisualAndAlertState(main, lv);
        }
        } finally {
            endMutationBatch();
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

    private boolean storeDrops(List<ItemStack> items, MainConfig main, JobSpec job, JobSpec.JobLevelSpec lv) {
        if (items.isEmpty()) return false;
        StorageInsertResult inserted = settings.storageEnabled()
            ? insertIntoStorageWithOverflow(items, effectiveMaxStorage())
            : new StorageInsertResult(0, items);
        if (inserted.inserted() > 0 && !storageSalePending() && hasAutoCompactFlag()) {
            if (UpgradeModuleService.compactStorageInPlace(storage) > 0) {
                storageOps.rebuildStorageIndex();
            }
        }
        if (!inserted.overflow().isEmpty() && shouldDropOverflow(main) && services.regionDispatcher() != null) {
            List<ItemStack> payload = List.copyOf(inserted.overflow());
            long cooldown = job.behaviorAs(
                JobBehaviorSpec.CollectorBehavior.class, JobBehaviorSpec.CollectorBehavior.DEFAULT
            ).overflowCooldownMs();
            services.regionDispatcher().submitChunkTask(position,
                    () -> RegionJobSupport.dropItemsAtPosition(position, payload, cooldown));
        }
        return inserted.inserted() > 0;
    }

    boolean shouldDropOverflow(MainConfig main) {
        if (!settings.storageEnabled()) return main.gameplay().dropWhenStorageDisabled();
        return main.gameplay().overflowPolicy() == MainConfig.OverflowPolicy.DROP;
    }

    public SellSummary recordExternalSale(int itemsSold, double gross, JobSpec.JobLevelSpec level,
                                          MachineDeposits.Result settlement) {
        var summary = storageOps.recordSettledSale(itemsSold, gross, level, settlement);
        log(id, customName, MinionLogType.SELL, summary.itemsSold() + " -> " + formatNumber(summary.netMoney()));
        return summary;
    }

    public static double netSaleAmount(double gross, JobSpec.JobLevelSpec level) {
        return MinionStorageAndEconomyOps.netSaleAmount(gross, level);
    }

    public boolean isSalePaused() {
        return salePaused || System.currentTimeMillis() < nextSaleAttemptMs;
    }

    public boolean isPausedForStats() {
        return !settings.working() || recoveryRequired() || isSalePaused();
    }

    public @Nullable String saleStatusKey() {
        return saleStatusKey;
    }

    public int recoveryEscrowCount() {
        int sum = 0;
        for (MinionStorageEntry e : recoveryEscrow) {
            sum += e.amount();
        }
        return sum;
    }

    public int reviewEscrowCount() {
        int sum = 0;
        for (MinionStorageEntry e : reviewEscrow) {
            sum += e.amount();
        }
        return sum;
    }

    public boolean isLinkedChestUnchangedUnsellable(long chestRevision, long configRevision) {
        return chestRevision >= 0L
                && linkedChestUnsellableRev == chestRevision
                && linkedChestUnsellableConfigRev == configRevision;
    }

    public void markLinkedChestUnsellable(long chestRevision, long configRevision) {
        if (chestRevision >= 0L) {
            this.linkedChestUnsellableRev = chestRevision;
            this.linkedChestUnsellableConfigRev = configRevision;
        }
    }

    public void clearLinkedChestUnsellable() {
        this.linkedChestUnsellableRev = -1L;
        this.linkedChestUnsellableConfigRev = -1L;
    }

    public void beginMutationBatch() {
        batchMutationDepth++;
    }

    public void endMutationBatch() {
        if (batchMutationDepth > 0 && --batchMutationDepth == 0) {
            visuals.flushPendingMutations();
        }
    }

    public void retrySale(long generation, boolean bankSpaceFreed) {
        if (generation != saleRetryGeneration) return;
        salePaused = false;
        nextSaleAttemptMs = 0L;
        actionTicks = compiledEffectiveInterval;
        if (bankSpaceFreed) {
            saleFailures = 0;
            clearLinkedChestUnsellable();
            wakeFromDormancy();
        }
    }

    public void recordSaleRoute(@Nullable String error, @Nullable UUID islandId) {
        UUID fullBankIsland = "bank-cap-reached".equals(error) ? islandId : null;
        String state = switch (error == null ? "" : error) {
            case "bank-cap-reached" -> "ui-labels.status-bank-full";
            case "machine-no-access" -> "ui-labels.status-no-machine-access";
            case "settlement-unknown" -> "ui-labels.status-review-locked";
            default -> null;
        };
        long generation = ++saleRetryGeneration;
        if (state != null) {
            var now = System.currentTimeMillis();
            long seconds = switch (Math.min(2, saleFailures++)) {
                case 0 -> 2;
                case 1 -> 10;
                default -> 60;
            };
            nextSaleAttemptMs = now + seconds * 1_000L;
            salePaused = true;
            if (services instanceof com.aether.minions.runtime.MinionRuntime runtime) {
                runtime.scheduleSaleRetry(this, fullBankIsland, seconds, generation);
            }
            if (!state.equals(saleStatusKey) && (lastSaleNoticeMs == 0L || now - lastSaleNoticeMs >= 300_000L) && services.plugin() != null) {
                Player owner = Bukkit.getPlayer(ownerId);
                if (owner != null) {
                    lastSaleNoticeMs = now;
                    owner.getScheduler().run(services.plugin(), task -> services.config().messages().send(owner, state), null);
                }
            }
        } else {
            if (services instanceof com.aether.minions.runtime.MinionRuntime runtime) {
                runtime.cancelSaleRetry(id());
            }
            saleFailures = 0;
            salePaused = false;
            nextSaleAttemptMs = 0L;
        }
        boolean statusChanged = !java.util.Objects.equals(saleStatusKey, state);
        saleStatusKey = state;
        if (statusChanged && services instanceof com.aether.minions.runtime.MinionRuntime rt) {
            rt.invalidatePlayerPapiCaches(ownerId);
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
        publishChange(true, MinionStorage.DIRTY_CORE);
        syncVisualAndAlertState(services.config().main(), compiledLevel);
        wakeFromDormancy();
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
        publishChange(true, MinionStorage.DIRTY_CORE);
        wakeFromDormancy();
        services.dispatchEvent(new MinionFeedEvent(cachedSnapshot, gained, sourceMinionId, false));
        services.appendLog(new MinionLogEntry(id, ownerId, sourceMinionId, "Feeder", MinionLogType.FEED, "+" + gained, System.currentTimeMillis()));
        return gained;
    }

    public void toggleWorking(UUID actorId, String actorName) {
        setWorking(actorId, actorName, !settings.working());
    }

    public void setWorking(UUID actorId, String actorName, boolean working) {
        if (this.settings.working() == working) {
            return;
        }
        this.settings = settings.withWorking(working);
        publishChange(true, MinionStorage.DIRTY_CORE);
        syncVisualAndAlertState(services.config().main(), resolveLevelSpec());
        if (working) {
            wakeFromDormancy();
        }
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
            publishChange(false, MinionStorage.DIRTY_CORE | MinionStorage.DIRTY_TRUSTED);
            log(actorId, actorName, MinionLogType.TRUST_ADD, targetName);
        }
    }

    public void removeTrusted(UUID actorId, String actorName, UUID trustedUuid, @Nullable String targetName) {
        if (trustedPlayers.remove(trustedUuid)) {
            publishChange(false, MinionStorage.DIRTY_CORE | MinionStorage.DIRTY_TRUSTED);
            log(actorId, actorName, MinionLogType.TRUST_REMOVE, targetName != null ? targetName : trustedUuid.toString());
        }
    }

    public void linkChest(UUID actorId, String actorName, @Nullable BlockPos chestPos) {
        this.linkedChest = chestPos;
        clearLinkedChestUnsellable();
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

    public List<ItemStack> takeStorageEntry(UUID entryId, int maxUnits) { return storageOps.takeStorageEntry(entryId, maxUnits); }
    public List<ItemStack> takeAllStorage() { return storageOps.takeAllStorage(); }
    public void refundUnplacedItems(List<ItemStack> leftovers) { storageOps.refundUnplacedItems(leftovers); }
    public void recoverUnsoldItems(List<ItemStack> items, boolean review) { storageOps.recoverUnsoldItems(items, review); }
    boolean recoveryRequired() { return !recoveryEscrow.isEmpty() || !reviewEscrow.isEmpty(); }
    public int resolveSaleReview(boolean release) {
        int entries = reviewEscrow.size();
        if (entries == 0) return 0;
        if (release) recoveryEscrow.addAll(reviewEscrow);
        reviewEscrow.clear();
        saleStatusKey = null;
        nextSaleAttemptMs = 0;
        publishChange(true, MinionStorage.DIRTY_CORE | MinionStorage.DIRTY_STORAGE);
        wakeFromDormancy();
        return entries;
    }

    public int smeltStorage() { return storageOps.smeltStorage(); }
    public int dropAllStorage(UUID actorId, String actorName) { return storageOps.dropAllStorage(actorId, actorName); }
    public boolean storageSalePending() { return storageOps.storageSalePending(); }
    public boolean saleBlocksPickup() {
        return !reviewEscrow.isEmpty() || storageOps.storageSalePending() || storageOps.payoutPending()
                || "seller".equals(jobId) && regionJobInFlight.get();
    }
    public CompletableFuture<SellSummary> sellSingleEntry(
            UUID entryId, UUID actorId, String actorName, OfflinePlayer seller) {
        return storageOps.sellStorage(entryId, actorId, actorName, seller);
    }
    public CompletableFuture<SellSummary> sellAllStorage(UUID actorId, String actorName, OfflinePlayer seller) {
        return storageOps.sellStorage(null, actorId, actorName, seller);
    }
    public CompletableFuture<UpgradeResult> upgrade(
            Player player, Executor global, BooleanSupplier stillActive) {
        return storageOps.upgrade(player, global, stillActive);
    }
    public void applySkin(UUID actorId, String actorName, @Nullable String nextSkinId) { storageOps.applySkin(actorId, actorName, nextSkinId); }
    public void refreshAppearanceOnReload() { storageOps.refreshAppearanceOnReload(); }
    public MinionStorage.StoredMinion toStoredMinion() { return storageOps.toStoredMinion(MinionStorage.DIRTY_ALL); }
    public MinionStorage.StoredMinion toStoredMinion(int dirtyMask) { return storageOps.toStoredMinion(dirtyMask); }
    public int totalStoredItems() { return storageOps.totalStoredItems(); }
    public int remainingStorageCapacity(JobSpec.JobLevelSpec lv) { return storageOps.remainingStorageCapacity(lv); }
    CompletableFuture<SellSummary> finalizeEconomySale(int itemsSold, double gross, JobSpec.JobLevelSpec lv) { return storageOps.finalizeEconomySale(itemsSold, gross, lv); }
    StorageInsertResult insertIntoStorageWithOverflow(List<ItemStack> stacks, int maxItems) { return storageOps.insertIntoStorageWithOverflow(stacks, maxItems); }
    int insertIntoStorage(List<ItemStack> stacks, int maxItems) { return storageOps.insertIntoStorage(stacks, maxItems); }
    void applyVisualStateInitial() { visuals.applyVisualStateInitial(); }
    void resolveAndApplySceneAppearance() { visuals.resolveAndApplySceneAppearance(); }
    void syncVisualAndAlertState(MainConfig main, @Nullable JobSpec.JobLevelSpec lv) { visuals.syncVisualAndAlertState(main, lv); }
    @Nullable JobSpec.JobLevelSpec resolveLevelSpec() { return visuals.resolveLevelSpec(); }
    @Nullable MinionPoseSpec resolveRestingPose() { return visuals.resolveRestingPose(); }
    void applyEquipmentToSceneNode() { visuals.applyEquipmentToSceneNode(); }
    @Nullable SkinSource resolveDesiredSkinSource() { return visuals.resolveDesiredSkinSource(); }
    void refreshHologram(boolean skipSendIfClean) { visuals.refreshHologram(skipSendIfClean); }
    void flushDirtyNodePackets() { visuals.flushDirtyNodePackets(); }
    void publishChange(boolean refreshHolo) { visuals.publishChange(refreshHolo, MinionStorage.DIRTY_CORE); }
    void publishChange(boolean refreshHolo, int dirtyBits) { visuals.publishChange(refreshHolo, dirtyBits); }
    MinionSnapshot buildSnapshot() { return visuals.buildSnapshot(); }
    @Nullable JobSpec resolveJobSpec() { return visuals.resolveJobSpec(); }
    void log(UUID actorId, String actorName, MinionLogType type, String detail) { visuals.log(actorId, actorName, type, detail); }
    String formatNumber(double value) { return visuals.formatNumber(value); }
}
