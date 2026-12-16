package com.aether.minions.actor;

import com.aether.common.metrics.SlidingWindowCounter;
import com.aether.hook.skin.SkinSource;
import com.aether.loop.ShardedEventLoop;
import com.aether.minions.api.event.MinionFeedEvent;
import com.aether.minions.api.model.MinionFacing;
import com.aether.minions.api.model.MinionLogEntry;
import com.aether.minions.api.model.MinionLogType;
import com.aether.minions.api.model.MinionSettings;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.api.model.MinionStorageEntry;
import com.aether.minions.api.model.MinionUpgradeEntry;
import com.aether.minions.config.JobSpec;
import com.aether.minions.config.MainConfig;
import com.aether.minions.config.MinionPoseSpec;
import com.aether.minions.config.PluginConfig;
import com.aether.minions.hook.MachineDeposits;
import com.aether.minions.job.JobServices;
import com.aether.minions.job.JobStrategy;
import com.aether.minions.job.ToolSupport;
import com.aether.minions.packet.MinionSceneNode;
import com.aether.minions.storage.MinionStorage;
import com.aether.packet.EntityIdAllocator;
import com.aether.runtime.spatial.BlockPos;
import com.aether.runtime.tx.TransactionGate;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Single-writer shard actor owning one minion's runtime state, virtual scene node,
 * internal storage transactions, upgrades, feeding, skin swaps, and lock-free snapshot publication.
 * Tick scheduling/work execution, sale retry coordination, storage/economy transactions, and
 * visual/hologram rendering are delegated to dedicated package collaborators.
 */
public final class MinionActor {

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

    final MinionStorageAndEconomyOps storageOps = new MinionStorageAndEconomyOps(this);
    final MinionVisualController visuals = new MinionVisualController(this);
    final MinionTickEngine tickEngine = new MinionTickEngine(this);
    final MinionSaleCoordinator saleCoordinator = new MinionSaleCoordinator(this);
    final MinionLoadoutOps loadoutOps = new MinionLoadoutOps(this);

    final UUID id;
    final UUID ownerId;
    final ShardedEventLoop shard;
    final JobServices services;
    final TransactionGate transactions;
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

    @Nullable byte[] customToolBytes;
    volatile @Nullable ItemStack cachedCustomTool;
    boolean toolDirty;
    long lastWorkAt;

    int batchMutationDepth;
    boolean pendingSnapshotDirty;
    boolean pendingHoloDirty;
    int pendingDirtyMask;
    volatile boolean dormant;

    long revision = 1L;
    volatile MinionSnapshot cachedSnapshot;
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
        this.customToolBytes = stored.customToolBytes();
        this.cachedCustomTool = ToolSupport.deserializeTool(this.customToolBytes);
        this.lastWorkAt = stored.lastWorkAt() > 0L ? stored.lastWorkAt() : System.currentTimeMillis();
        if (stored.upgrades() != null) {
            this.upgrades.addAll(stored.upgrades());
        }
        this.shard = shard;
        this.services = services;
        TransactionGate sharedGate = services.transactions();
        this.transactions = sharedGate != null ? sharedGate : new TransactionGate();
        this.entityIdAllocator = entityIdAllocator;
        this.sceneNode = sceneNode;
        tickEngine.recompileTickState(services.config());
        this.cachedSnapshot = buildSnapshot();
        if (sceneNode != null) {
            applyVisualStateInitial();
        }
    }

    public UUID id() { return id; }
    public UUID ownerId() { return ownerId; }
    public ShardedEventLoop shard() { return shard; }
    public JobStrategy strategy() { return strategy; }
    public @Nullable MinionSceneNode sceneNode() { return sceneNode; }
    public MinionSnapshot snapshot() { return cachedSnapshot; }
    public TransactionGate transactions() { return transactions; }
    public boolean isDormant() { return dormant; }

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

    public int effectiveMaxStorage() { return tickEngine.effectiveMaxStorage(); }
    boolean hasAutoCompactFlag() { return tickEngine.hasAutoCompactFlag(); }
    boolean hasAutoSmeltFlag() { return tickEngine.hasAutoSmeltFlag(); }
    boolean hasAutoSellFlag() { return tickEngine.hasAutoSellFlag(); }
    public long lastWorkAt() { return lastWorkAt; }

    public void touchLastWorkAt(long timestampMs) {
        if (timestampMs > this.lastWorkAt) {
            this.lastWorkAt = timestampMs;
        }
    }

    public SlidingWindowCounter salesTracker() { return salesTracker; }

    public double recentSalesRevenue() {
        long windowMs = services.config().main().gameplay().salesWindowSeconds() * 1000L;
        return salesTracker.snapshot(System.currentTimeMillis(), windowMs).valueDouble();
    }

    public long recentSalesItems() {
        long windowMs = services.config().main().gameplay().salesWindowSeconds() * 1000L;
        return salesTracker.snapshot(System.currentTimeMillis(), windowMs).count();
    }

    public @Nullable ItemStack customTool() { return loadoutOps.customTool(); }
    public @Nullable ItemStack equipCustomTool(UUID actorId, String actorName, @Nullable ItemStack nextTool) { return loadoutOps.equipCustomTool(actorId, actorName, nextTool); }
    public @Nullable ItemStack unequipCustomTool(UUID actorId, String actorName) { return loadoutOps.unequipCustomTool(actorId, actorName); }
    public List<MinionUpgradeEntry> upgrades() { return List.copyOf(upgrades); }
    public boolean hasActiveUpgrade(String moduleId) { return tickEngine.hasActiveUpgrade(moduleId); }
    void recompileTickState(PluginConfig cfg) { tickEngine.recompileTickState(cfg); }
    public @Nullable MinionUpgradeEntry installUpgrade(UUID actorId, String actorName, MinionUpgradeEntry next) { return loadoutOps.installUpgrade(actorId, actorName, next); }
    public @Nullable MinionUpgradeEntry removeUpgrade(UUID actorId, String actorName, int slotIndex) { return loadoutOps.removeUpgrade(actorId, actorName, slotIndex); }
    public List<ItemStack> drainRefundableUpgradeItems() { return loadoutOps.drainRefundableUpgradeItems(); }

    public int applyOfflineCatchup(int cycles, int hungerConsumed, List<ItemStack> producedDrops, int expGained) {
        return tickEngine.applyOfflineCatchup(cycles, hungerConsumed, producedDrops, expGained);
    }

    public void addSnapshotListener(Consumer<MinionSnapshot> listener) { snapshotListeners.addIfAbsent(listener); }
    public void removeSnapshotListener(Consumer<MinionSnapshot> listener) { snapshotListeners.remove(listener); }
    public boolean tryBeginRegionJob() { return regionJobInFlight.compareAndSet(false, true); }
    public void finishRegionJob() { regionJobInFlight.set(false); }
    public boolean cachedHasWater() { return tickEngine.cachedHasWater(); }
    public boolean isWaterScanned() { return tickEngine.isWaterScanned(); }
    public void updateWaterCache(boolean hasWater) { tickEngine.updateWaterCache(hasWater); }

    public void onShardTick() { tickEngine.onShardTick(); }
    public void submitWorkOutcome(JobStrategy.WorkOutcome outcome) { shard.execute(() -> completeWorkCycle(outcome)); }
    public void completeWorkCycle(JobStrategy.WorkOutcome outcome) { tickEngine.completeWorkCycle(outcome); }

    public SellSummary recordExternalSale(int itemsSold, double gross, JobSpec.JobLevelSpec level,
                                          MachineDeposits.Result settlement) {
        var summary = storageOps.recordSettledSale(itemsSold, gross, level, settlement);
        log(id, customName, MinionLogType.SELL, summary.itemsSold() + " -> " + formatNumber(summary.netMoney()));
        return summary;
    }

    public boolean isSalePaused() { return saleCoordinator.isSalePaused(); }
    public boolean isPausedForStats() { return saleCoordinator.isPausedForStats(); }
    public @Nullable String saleStatusKey() { return saleCoordinator.saleStatusKey(); }
    public int recoveryEscrowCount() { return saleCoordinator.recoveryEscrowCount(); }
    public int reviewEscrowCount() { return saleCoordinator.reviewEscrowCount(); }
    public boolean isLinkedChestUnchangedUnsellable(long chestRev, long cfgRev) { return saleCoordinator.isLinkedChestUnchangedUnsellable(chestRev, cfgRev); }
    public void markLinkedChestUnsellable(long chestRev, long cfgRev) { saleCoordinator.markLinkedChestUnsellable(chestRev, cfgRev); }
    public void clearLinkedChestUnsellable() { saleCoordinator.clearLinkedChestUnsellable(); }
    public void retrySale(long generation, boolean bankSpaceFreed) { saleCoordinator.retrySale(generation, bankSpaceFreed); }
    public void recordSaleRoute(@Nullable String error, @Nullable UUID islandId) { saleCoordinator.recordSaleRoute(error, islandId); }
    boolean recoveryRequired() { return saleCoordinator.recoveryRequired(); }
    public int resolveSaleReview(boolean release) { return saleCoordinator.resolveSaleReview(release); }

    public void beginMutationBatch() { batchMutationDepth++; }

    public void endMutationBatch() {
        if (batchMutationDepth > 0 && --batchMutationDepth == 0) {
            visuals.flushPendingMutations();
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
        syncVisualAndAlertState(services.config().main(), tickEngine.compiledLevel());
        wakeFromDormancy();
        if (delta > 0) {
            services.dispatchEvent(new MinionFeedEvent(cachedSnapshot, delta, sourceId, byMoney));
        }
    }

    public int applyFeedPulse(int restoreAmount, UUID sourceMinionId) {
        JobSpec job = resolveJobSpec();
        int max = job != null ? job.levelConfig(level).maxHunger() : 100;
        if (hunger >= max || restoreAmount <= 0) return 0;
        int next = Math.min(max, hunger + restoreAmount);
        int gained = next - hunger;
        if (gained <= 0) return 0;
        this.hunger = next;
        services.appendLog(new MinionLogEntry(id, ownerId, sourceMinionId, "Feeder", MinionLogType.FEED, "+" + gained, System.currentTimeMillis()));
        publishChange(true, MinionStorage.DIRTY_CORE);
        wakeFromDormancy();
        services.dispatchEvent(new MinionFeedEvent(cachedSnapshot, gained, sourceMinionId, false));
        return gained;
    }

    public void toggleWorking(UUID actorId, String actorName) { setWorking(actorId, actorName, !settings.working()); }

    public void setWorking(UUID actorId, String actorName, boolean working) {
        if (this.settings.working() == working) return;
        this.settings = settings.withWorking(working);
        publishChange(true, MinionStorage.DIRTY_CORE);
        syncVisualAndAlertState(services.config().main(), resolveLevelSpec());
        if (working) wakeFromDormancy();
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
        if (sanitized.length() > maxLen) sanitized = sanitized.substring(0, maxLen);
        if (sanitized.isEmpty()) return;
        this.customName = sanitized;
        publishChange(true);
        log(actorId, actorName, MinionLogType.RENAME, sanitized);
    }

    public void resetName(UUID actorId, String actorName) {
        JobSpec job = resolveJobSpec();
        String base = job != null ? job.customName() : customName;
        rename(actorId, actorName, base.replace("{player}", ownerName).replace("{owner}", ownerName));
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
            actorId, actorName,
            chestPos != null ? MinionLogType.LINK_CHEST : MinionLogType.UNLINK_CHEST,
            chestPos != null ? chestPos.world() + "@" + chestPos.x() + "," + chestPos.y() + "," + chestPos.z() : "UNLINKED"
        );
    }

    public int drainCollectedExp() {
        int amount = this.exp;
        if (amount <= 0) return 0;
        this.exp = 0;
        publishChange(true);
        return amount;
    }

    public List<ItemStack> takeStorageEntry(UUID entryId, int maxUnits) { return storageOps.takeStorageEntry(entryId, maxUnits); }
    public List<ItemStack> takeAllStorage() { return storageOps.takeAllStorage(); }
    public void refundUnplacedItems(List<ItemStack> leftovers) { storageOps.refundUnplacedItems(leftovers); }
    public void recoverUnsoldItems(List<ItemStack> items, boolean review) { storageOps.recoverUnsoldItems(items, review); }
    public int smeltStorage() { return storageOps.smeltStorage(); }
    public int dropAllStorage(UUID actorId, String actorName) { return storageOps.dropAllStorage(actorId, actorName); }
    public boolean storageSalePending() { return storageOps.storageSalePending(); }
    public boolean saleBlocksPickup() { return saleCoordinator.saleBlocksPickup(storageOps.storageSalePending(), storageOps.payoutPending(), regionJobInFlight.get()); }

    public CompletableFuture<SellSummary> sellSingleEntry(UUID entryId, UUID actorId, String actorName, OfflinePlayer seller) {
        return storageOps.sellStorage(entryId, actorId, actorName, seller != null ? seller.getUniqueId() : ownerId);
    }

    public CompletableFuture<SellSummary> sellSingleEntry(UUID entryId, UUID actorId, String actorName, @Nullable UUID sellerId) {
        return storageOps.sellStorage(entryId, actorId, actorName, sellerId);
    }

    public CompletableFuture<SellSummary> sellAllStorage(UUID actorId, String actorName, OfflinePlayer seller) {
        return storageOps.sellStorage(null, actorId, actorName, seller != null ? seller.getUniqueId() : ownerId);
    }

    public CompletableFuture<SellSummary> sellAllStorage(UUID actorId, String actorName, @Nullable UUID sellerId) {
        return storageOps.sellStorage(null, actorId, actorName, sellerId);
    }

    public CompletableFuture<UpgradeResult> upgrade(Player player, Executor global, BooleanSupplier stillActive) {
        return storageOps.upgrade(player, global, stillActive);
    }

    public <T, R> CompletableFuture<R> onShard(CompletableFuture<T> stage, Function<T, R> action) {
        return storageOps.onShard(stage, action);
    }

    public void applySkin(UUID actorId, String actorName, @Nullable String nextSkinId) { storageOps.applySkin(actorId, actorName, nextSkinId); }
    public void refreshAppearanceOnReload() { storageOps.refreshAppearanceOnReload(); }
    public MinionStorage.StoredMinion toStoredMinion() { return storageOps.toStoredMinion(MinionStorage.DIRTY_ALL); }
    public MinionStorage.StoredMinion toStoredMinion(int dirtyMask) { return storageOps.toStoredMinion(dirtyMask); }
    public int totalStoredItems() { return storageOps.totalStoredItems(); }
    public int remainingStorageCapacity(JobSpec.JobLevelSpec lv) { return storageOps.remainingStorageCapacity(lv); }
    CompletableFuture<SellSummary> finalizeEconomySale(List<ItemStack> held, int itemsSold, double gross, JobSpec.JobLevelSpec lv) { return storageOps.finalizeEconomySale(MachineDeposits.toMarginalItems(held), itemsSold, gross, lv); }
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
    public void onHologramViewerEnter() { visuals.onHologramViewerEnter(); }
    boolean commitWorkCycleVisuals(boolean changed, int dirtyBits, @Nullable BlockPos focusPoint,
                                   MainConfig main, @Nullable JobSpec.JobLevelSpec lv) {
        return visuals.commitWorkCycle(changed, dirtyBits, focusPoint, main, lv);
    }
    void flushDirtyNodePackets() { visuals.flushDirtyNodePackets(); }
    void publishChange(boolean refreshHolo) { visuals.publishChange(refreshHolo, MinionStorage.DIRTY_CORE); }
    void publishChange(boolean refreshHolo, int dirtyBits) { visuals.publishChange(refreshHolo, dirtyBits); }
    MinionSnapshot buildSnapshot() { return visuals.buildSnapshot(); }
    @Nullable JobSpec resolveJobSpec() { return visuals.resolveJobSpec(); }
    void log(UUID actorId, String actorName, MinionLogType type, String detail) { visuals.log(actorId, actorName, type, detail); }
    String formatNumber(double value) { return visuals.formatNumber(value); }
}
