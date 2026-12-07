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
import com.aether.minions.config.MainConfig;
import com.aether.config.paper.MessageBundle;
import com.aether.minions.config.MinionPoseSpec;
import com.aether.minions.config.PluginConfig;
import com.aether.minions.job.JobServices;
import com.aether.minions.hook.MachineDeposits;
import com.aether.minions.job.JobStrategy;
import com.aether.minions.job.RegionJobSupport;
import com.aether.packet.EntityIdAllocator;
import com.aether.minions.packet.MinionSceneNode;
import com.aether.packet.PacketInteractionRouter;
import com.aether.item.InventoryDrops;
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
 * Storage, smelting, selling, and upgrade operations extracted from {@link MinionActor}.
 */
final class MinionStorageAndEconomyOps {

    private final MinionActor actor;
    public static final String SALE_GATE = "minions:storage-sale";
    public static final String UPGRADE_GATE = "minions:upgrade";
    private static final java.time.Duration LEASE = java.time.Duration.ofSeconds(15);
    private int pendingPayouts;
    private final com.aether.item.PlainMaterialIndex<Integer> plainStorageIndex = new com.aether.item.PlainMaterialIndex<>();

    void rebuildStorageIndex() {
        plainStorageIndex.clear();
        for (int i = 0, n = actor.storage.size(); i < n; i++) {
            MinionStorageEntry e = actor.storage.get(i);
            if (!e.hasComponentOverrides()) {
                plainStorageIndex.putIfPlain(e.material(), false, i);
            }
        }
    }

    boolean storageSalePending() { return MinionActor.TRANSACTIONS.active(SALE_GATE, actor.id.toString()); }
    boolean payoutPending() { return pendingPayouts != 0; }

    MinionStorageAndEconomyOps(MinionActor actor) {
        this.actor = actor;
    }

    public List<ItemStack> takeStorageEntry(UUID entryId, int maxUnits) {
        if (storageSalePending() || maxUnits <= 0) {
            return List.of();
        }
        for (int i = 0; i < actor.storage.size(); i++) {
            MinionStorageEntry entry = actor.storage.get(i);
            if (!entry.entryId().equals(entryId)) {
                continue;
            }
            int take = Math.min(maxUnits, entry.amount());
            if (take <= 0) {
                return List.of();
            }
            int remaining = entry.amount() - take;
            if (remaining <= 0) {
                actor.storage.remove(i);
                rebuildStorageIndex();
            } else {
                actor.storage.set(i, entry.withAmount(remaining));
            }
            actor.publishChange(true, MinionStorage.DIRTY_CORE | MinionStorage.DIRTY_STORAGE);
            actor.wakeFromDormancy();
            return splitToVanillaStacks(entry.prototype(), take);
        }
        return List.of();
    }

    public List<ItemStack> takeAllStorage() {
        if (storageSalePending() || actor.storage.isEmpty() && actor.recoveryEscrow.isEmpty()) {
            return List.of();
        }
        List<ItemStack> out = new ArrayList<>();
        for (MinionStorageEntry entry : actor.storage) {
            out.addAll(splitToVanillaStacks(entry.prototype(), entry.amount()));
        }
        for (MinionStorageEntry entry : actor.recoveryEscrow) {
            out.addAll(splitToVanillaStacks(entry.prototype(), entry.amount()));
        }
        actor.storage.clear();
        plainStorageIndex.clear();
        actor.recoveryEscrow.clear();
        actor.publishChange(true, MinionStorage.DIRTY_CORE | MinionStorage.DIRTY_STORAGE);
        actor.wakeFromDormancy();
        return out;
    }

    public void refundUnplacedItems(List<ItemStack> leftovers) {
        if (leftovers == null || leftovers.isEmpty()) return;
        int cap = actor.effectiveMaxStorage();
        var result = insertIntoStorageWithOverflow(leftovers, cap);
        storeInEscrow(result.overflow(), actor.recoveryEscrow);
        actor.publishChange(true, MinionStorage.DIRTY_CORE | MinionStorage.DIRTY_STORAGE);
    }

    void recoverUnsoldItems(List<ItemStack> items, boolean review) {
        if (items.isEmpty()) return;
        storeInEscrow(items, review ? actor.reviewEscrow : actor.recoveryEscrow);
        actor.publishChange(true, MinionStorage.DIRTY_CORE | MinionStorage.DIRTY_STORAGE);
    }

    private static void storeInEscrow(List<ItemStack> items, List<MinionStorageEntry> escrow) {
        for (ItemStack stack : items) {
            if (stack != null && stack.getType() != Material.AIR && stack.getAmount() > 0) {
                mergeEntryLinear(escrow, stack, stack.getAmount());
            }
        }
    }

    public int smeltStorage() {
        Map<Material, Material> smeltMap = actor.services.config().smeltMap();
        if (storageSalePending() || actor.storage.isEmpty() || smeltMap.isEmpty()) {
            return 0;
        }
        int smeltedCount = 0;
        List<MinionStorageEntry> rebuilt = new ArrayList<>(actor.storage.size());
        for (MinionStorageEntry entry : actor.storage) {
            Material result = smeltMap.get(entry.material());
            if (result != null && result != entry.material()) {
                smeltedCount += entry.amount();
                mergeEntryLinear(rebuilt, ItemStack.of(result, 1), entry.amount());
            } else {
                mergeEntryLinear(rebuilt, entry.prototype(), entry.amount());
            }
        }
        if (smeltedCount > 0) {
            actor.storage.clear();
            actor.storage.addAll(rebuilt);
            rebuildStorageIndex();
            actor.publishChange(true, MinionStorage.DIRTY_CORE | MinionStorage.DIRTY_STORAGE);
        }
        return smeltedCount;
    }

    public int dropAllStorage(UUID actorId, String actorName) {
        if (storageSalePending() || actor.storage.isEmpty()) {
            return 0;
        }
        int totalCount = 0;
        List<ItemStack> drops = new ArrayList<>(actor.storage.size());
        for (MinionStorageEntry entry : actor.storage) {
            totalCount += entry.amount();
            drops.addAll(splitToVanillaStacks(entry.prototype(), entry.amount()));
        }
        actor.storage.clear();
        plainStorageIndex.clear();
        actor.publishChange(true, MinionStorage.DIRTY_CORE | MinionStorage.DIRTY_STORAGE);
        actor.syncVisualAndAlertState(actor.services.config().main(), actor.resolveLevelSpec());
        actor.wakeFromDormancy();
        if (totalCount > 0) {
            actor.log(actorId, actorName, MinionLogType.DROP, String.valueOf(totalCount));
            if (actor.services.regionDispatcher() != null) {
                List<ItemStack> payload = List.copyOf(drops);
                JobSpec job = actor.resolveJobSpec();
                long cooldownMs = job != null
                    ? job.behaviorAs(JobBehaviorSpec.CollectorBehavior.class, JobBehaviorSpec.CollectorBehavior.DEFAULT).overflowCooldownMs()
                    : 10_000L;
                actor.services.regionDispatcher().submitChunkTask(
                    actor.position,
                    () -> RegionJobSupport.dropItemsAtPosition(actor.position, payload, cooldownMs)
                );
            }
        }
        return totalCount;
    }

    public CompletableFuture<MinionActor.SellSummary> sellStorage(
            @Nullable UUID entryId, UUID actorId, String actorName, OfflinePlayer seller) {
        JobSpec job = actor.resolveJobSpec();
        if (storageSalePending() || !actor.reviewEscrow.isEmpty() || job == null || actor.storage.isEmpty()) {
            return CompletableFuture.completedFuture(MinionActor.SellSummary.EMPTY);
        }
        JobSpec.JobLevelSpec level = job.levelConfig(actor.level);
        boolean filter = !"slayer".equalsIgnoreCase(job.strategy()) && !"spawner".equalsIgnoreCase(job.strategy());
        Map<UUID, Integer> quantities = new java.util.HashMap<>();
        int sold = 0;
        double gross = 0;
        for (var entry : actor.storage) {
            if (entryId != null && !entryId.equals(entry.entryId())
                    || filter && !job.isTargetAllowed(entry.prototype().getType().name())) continue;
            double price = actor.services.worth().unitPrice(entry.prototype(), seller);
            if (price <= 0 || !Double.isFinite(price)) continue;
            quantities.put(entry.entryId(), entry.amount());
            sold += entry.amount();
            gross += price * entry.amount();
        }
        if (quantities.isEmpty()) return CompletableFuture.completedFuture(MinionActor.SellSummary.EMPTY);
        var permit = MinionActor.TRANSACTIONS.tryAcquire(SALE_GATE, actor.id.toString(), LEASE).orElse(null);
        if (permit == null) return CompletableFuture.completedFuture(MinionActor.SellSummary.EMPTY);
        int itemCount = sold;
        double total = gross;
        var payout = new CompletableFuture<MinionActor.SellSummary>();
        var delay = MinionActor.TRANSACTIONS.testDelay(SALE_GATE);
        onShard(delay, ignored -> {
            if (!permit.beginSettlement()) {
                payout.complete(MinionActor.SellSummary.EMPTY);
            } else {
                finalizeEconomySale(itemCount, total, level).whenComplete((summary, error) -> {
                    if (error != null) payout.completeExceptionally(error);
                    else payout.complete(summary);
                });
            }
            return null;
        }).exceptionally(error -> {
            payout.completeExceptionally(error);
            return null;
        });
        return onShard(payout, summary -> {
            boolean review = summary.reviewRequired();
            if (summary.itemsSold() == 0 && !review) return summary;
            for (var entries = actor.storage.listIterator(); entries.hasNext();) {
                var entry = entries.next();
                int soldCount = quantities.getOrDefault(entry.entryId(), 0);
                if (soldCount == 0) continue;
                if (review) mergeEntryLinear(actor.reviewEscrow, entry.prototype(), soldCount);
                if (soldCount == entry.amount()) entries.remove();
                else entries.set(entry.withAmount(entry.amount() - soldCount));
            }
            rebuildStorageIndex();
            actor.publishChange(true, MinionStorage.DIRTY_CORE | MinionStorage.DIRTY_STORAGE);
            actor.syncVisualAndAlertState(actor.services.config().main(), level);
            actor.wakeFromDormancy();
            if (!review) actor.log(actorId, actorName, MinionLogType.SELL, summary.itemsSold() + " -> " + actor.formatNumber(summary.netMoney()));
            return summary;
        }).whenComplete((summary, error) -> permit.close());
    }

    public CompletableFuture<MinionActor.UpgradeResult> upgrade(
            Player player, Executor global, BooleanSupplier stillActive) {
        JobSpec job = actor.resolveJobSpec();
        if (job == null) return upgradeFailure("common.job-missing");
        if (MinionActor.TRANSACTIONS.active(UPGRADE_GATE, actor.id.toString())) return upgradeFailure("upgrade.in-progress");
        JobSpec.JobLevelSpec next = job.nextLevelConfig(actor.level);
        if (next == null) return upgradeFailure("upgrade.max-level");
        if (!stillActive.getAsBoolean()) return upgradeFailure("upgrade.changed");
        double price = next.upgradePrice();
        int previous = actor.level;
        if (price <= 0) return CompletableFuture.completedFuture(commitUpgrade(player, next, previous, 0));

        var permit = MinionActor.TRANSACTIONS.tryAcquire(UPGRADE_GATE, actor.id.toString(), LEASE).orElse(null);
        if (permit == null) return upgradeFailure("upgrade.in-progress");
        var debit = MinionActor.TRANSACTIONS.testDelay(UPGRADE_GATE).thenCompose(ignored ->
                stillActive.getAsBoolean() && permit.active() ? MachineDeposits.beginUpgrade(
                        actor.services, player, actor.ownerId, actor.position, price, global)
                        : CompletableFuture.completedFuture(null));
        var result = new CompletableFuture<MinionActor.UpgradeResult>();
        onShard(debit.exceptionally(error -> null), refund -> {
            if (refund == null) {
                result.complete(new MinionActor.UpgradeResult(false, "upgrade.no-money", actor.level, price));
            } else if (permit.active() && stillActive.getAsBoolean() && actor.level == previous && actor.resolveJobSpec() == job) {
                result.complete(commitUpgrade(player, next, previous, price));
            } else {
                refund.get().whenComplete((ok, error) -> {
                    if (error != null || !ok) logUpgradeRefundFailure(player, price, error);
                    result.complete(new MinionActor.UpgradeResult(false, "upgrade.changed", previous, price));
                });
            }
            return null;
        }).exceptionally(error -> {
            result.completeExceptionally(error);
            return null;
        });
        return result.whenComplete((upgrade, error) -> permit.close());
    }

    private void logUpgradeRefundFailure(Player player, double price, @Nullable Throwable error) {
        if (actor.services.plugin() != null) {
            actor.services.plugin().getLogger().log(java.util.logging.Level.SEVERE, "Minion upgrade refund failed: minion="
                    + actor.id + ", player=" + player.getUniqueId() + ", price=" + price, error);
        }
    }

    private CompletableFuture<MinionActor.UpgradeResult> upgradeFailure(String message) {
        return CompletableFuture.completedFuture(new MinionActor.UpgradeResult(false, message, actor.level, 0));
    }

    private MinionActor.UpgradeResult commitUpgrade(Player actorPlayer, JobSpec.JobLevelSpec next, int previous, double price) {
        actor.level = next.level();
        if (actor.services.config().main().gameplay().refillHungerOnUpgrade()) {
            actor.hunger = next.maxHunger();
        } else {
            actor.hunger = Math.min(actor.hunger, next.maxHunger());
        }
        actor.recompileTickState(actor.services.config());
        if (next.appearance().evolvedAtThisLevel()) {
            actor.resolveAndApplySceneAppearance();
            actor.services.config().playSound(actorPlayer, "level-evolve");
        } else {
            actor.applyEquipmentToSceneNode();
        }
        actor.publishChange(true, MinionStorage.DIRTY_CORE);
        actor.syncVisualAndAlertState(actor.services.config().main(), next);
        actor.wakeFromDormancy();
        actor.services.dispatchEvent(new MinionUpgradeEvent(actorPlayer, actor.cachedSnapshot, previous, actor.level, price));
        actor.log(actorPlayer.getUniqueId(), actorPlayer.getName(), MinionLogType.UPGRADE, previous + " -> " + actor.level);
        return new MinionActor.UpgradeResult(true, "minion-upgraded", actor.level, price);
    }

    public void applySkin(UUID actorId, String actorName, @Nullable String nextSkinId) {
        actor.skinId = nextSkinId;
        actor.recompileTickState(actor.services.config());
        actor.resolveAndApplySceneAppearance();
        actor.publishChange(false, MinionStorage.DIRTY_CORE);
        actor.log(actorId, actorName, MinionLogType.SKIN_CHANGE, nextSkinId != null ? nextSkinId : "DEFAULT");
    }

    public void refreshAppearanceOnReload() {
        JobSpec job = actor.resolveJobSpec();
        if (job != null) {
            actor.jobId = job.id();
        }
        actor.recompileTickState(actor.services.config());
        actor.resolveAndApplySceneAppearance();
        actor.publishChange(false, MinionStorage.DIRTY_CORE);
    }

    public MinionStorage.StoredMinion toStoredMinion(int dirtyMask) {
        return new MinionStorage.StoredMinion(
            actor.id,
            actor.ownerId,
            actor.ownerName,
            actor.jobId,
            actor.customName,
            actor.position,
            actor.facing,
            actor.level,
            actor.stats,
            actor.exp,
            actor.hunger,
            actor.skinId,
            actor.linkedChest,
            actor.settings,
            Set.copyOf(actor.trustedPlayers),
            List.copyOf(actor.storage),
            actor.customToolBytes,
            actor.lastWorkAt,
            List.copyOf(actor.upgrades),
            List.copyOf(actor.recoveryEscrow),
            List.copyOf(actor.reviewEscrow),
            dirtyMask
        );
    }

    public int totalStoredItems() {
        int sum = 0;
        for (MinionStorageEntry entry : actor.storage) {
            sum += entry.amount();
        }
        return sum;
    }

    public int remainingStorageCapacity(JobSpec.JobLevelSpec lv) {
        return Math.max(0, actor.effectiveMaxStorage() - totalStoredItems());
    }

    CompletableFuture<List<ItemStack>> sellDirectStacksReturningRemainder(List<ItemStack> stacks, JobSpec.JobLevelSpec lv) {
        OfflinePlayer seller = Bukkit.getServer() != null ? Bukkit.getOfflinePlayer(actor.ownerId) : null;
        if (seller == null || !actor.services.economy().isAvailable()) {
            return CompletableFuture.completedFuture(stacks);
        }
        double gross = 0.0;
        int itemsSold = 0;
        List<ItemStack> unsold = new ArrayList<>();
        for (ItemStack s : stacks) {
            if (s == null || s.getType() == Material.AIR || s.getAmount() <= 0) {
                continue;
            }
            double unit = actor.services.worth().unitPrice(s, seller);
            if (unit > 0.0) {
                itemsSold += s.getAmount();
                gross += unit * s.getAmount();
            } else {
                unsold.add(s);
            }
        }
        if (itemsSold <= 0) return CompletableFuture.completedFuture(unsold);
        return finalizeEconomySale(itemsSold, gross, lv).thenApply(summary -> {
            if (summary.itemsSold() == 0) {
                // Preserve failed sales even when the ordinary overflow policy discards drops.
                recoverUnsoldItems(stacks, summary.reviewRequired());
                return List.of();
            }
            return unsold;
        });
    }

    CompletableFuture<MinionActor.SellSummary> finalizeEconomySale(
            int itemsSold, double gross, JobSpec.JobLevelSpec lv) {
        var economy = actor.services.economy();
        if (!economy.isAvailable() || Bukkit.getServer() == null || itemsSold <= 0) {
            return CompletableFuture.completedFuture(MinionActor.SellSummary.EMPTY);
        }
        OfflinePlayer seller = Bukkit.getOfflinePlayer(actor.ownerId);
        double net = netSaleAmount(gross, lv);
        if (!Double.isFinite(net) || net <= 0) {
            return CompletableFuture.completedFuture(MinionActor.SellSummary.EMPTY);
        }
        pendingPayouts++;
        var paid = MachineDeposits.reserve(actor.services, seller, actor.position, net)
                .thenCompose(reservation -> reservation.accepted()
                        ? reservation.commit().apply(net)
                        : CompletableFuture.completedFuture(new MachineDeposits.Result(false, reservation.error(), 0, 0, reservation.islandId())))
                .exceptionally(error -> {
                    if (actor.services.plugin() != null) actor.services.plugin().getLogger().log(java.util.logging.Level.SEVERE,
                            "Minion sale failed: minion=" + actor.id + ", owner=" + actor.ownerId + ", amount=" + net, error);
                    return new MachineDeposits.Result(false, "settlement-unknown", 0, 0);
                });
        return onShard(paid, result -> {
            pendingPayouts--;
            if (!result.success()) {
                actor.recordSaleRoute(result.error(), result.islandId());
                return "settlement-unknown".equals(result.error()) ? MinionActor.SellSummary.REVIEW : MinionActor.SellSummary.EMPTY;
            }
            actor.recordSaleRoute(null, null);
            return recordSettledSale(itemsSold, gross, lv, result);
        });
    }

    MinionActor.SellSummary recordSettledSale(int itemsSold, double gross, JobSpec.JobLevelSpec lv,
                                              MachineDeposits.Result settlement) {
        double taxPct = Math.clamp(lv.taxPercent(), 0, 100);
        double net = (settlement.treasury() + settlement.wallet()) / 100.0;
        long windowMs = actor.services.config().main().gameplay().salesWindowSeconds() * 1000L;
        actor.salesTracker.record(System.currentTimeMillis(), windowMs, itemsSold, net);
        var notifier = actor.services.sellNotifier();
        if (notifier != null) notifier.recordSale(actor.ownerId, itemsSold, net);
        try {
            actor.services.dispatchEvent(new MinionSellEvent(actor.cachedSnapshot, itemsSold, gross, net, taxPct));
        } catch (RuntimeException ex) {
            if (actor.services.plugin() != null) actor.services.plugin().getLogger().log(java.util.logging.Level.WARNING,
                    "Could not dispatch completed minion sale", ex);
        }
        return new MinionActor.SellSummary(itemsSold, gross, net, taxPct);
    }

    public static double netSaleAmount(double gross, JobSpec.JobLevelSpec level) {
        return gross * (1.0 - Math.clamp(level.taxPercent(), 0, 100) / 100.0) * Math.max(0.0, level.sellMultiplier());
    }

    private <T, R> CompletableFuture<R> onShard(
            CompletableFuture<T> stage, java.util.function.Function<T, R> action) {
        if (stage.isDone()) return stage.thenApply(action);
        return stage.thenApplyAsync(action, actor.shard()::execute);
    }

    MinionActor.StorageInsertResult insertIntoStorageWithOverflow(List<ItemStack> stacks, int maxItems) {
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
            mergeIntoPrimaryStorage(stack, add);
            inserted += add;
            remainingSpace -= add;
            if (add < stack.getAmount()) {
                ItemStack rem = stack.clone();
                rem.setAmount(stack.getAmount() - add);
                overflow.add(rem);
            }
        }
        return new MinionActor.StorageInsertResult(inserted, overflow);
    }

    int insertIntoStorage(List<ItemStack> stacks, int maxItems) {
        return insertIntoStorageWithOverflow(stacks, maxItems).inserted();
    }

    private void mergeIntoPrimaryStorage(ItemStack prototype, int addAmount) {
        if (addAmount <= 0) return;
        if (!com.aether.item.ItemComponents.hasComponentOverrides(prototype)) {
            Material mat = prototype.getType();
            Integer idx = plainStorageIndex.get(mat);
            if (idx != null && idx >= 0 && idx < actor.storage.size()) {
                MinionStorageEntry existing = actor.storage.get(idx);
                if (!existing.hasComponentOverrides() && existing.material() == mat && existing.amount() <= Integer.MAX_VALUE - addAmount) {
                    actor.storage.set(idx, existing.withAmount(existing.amount() + addAmount));
                    return;
                }
            }
            ItemStack one = prototype.clone();
            one.setAmount(1);
            int newIndex = actor.storage.size();
            actor.storage.add(new MinionStorageEntry(UUID.randomUUID(), one, addAmount));
            plainStorageIndex.putIfPlain(mat, false, newIndex);
            return;
        }
        mergeEntryLinear(actor.storage, prototype, addAmount);
    }

    static void mergeEntryLinear(List<MinionStorageEntry> list, ItemStack prototype, int addAmount) {
        if (addAmount <= 0) {
            return;
        }
        for (int i = 0; i < list.size(); i++) {
            MinionStorageEntry existing = list.get(i);
            if (existing.amount() <= Integer.MAX_VALUE - addAmount && existing.isSimilarTo(prototype)) {
                list.set(i, existing.withAmount(existing.amount() + addAmount));
                return;
            }
        }
        ItemStack one = prototype.clone();
        one.setAmount(1);
        list.add(new MinionStorageEntry(UUID.randomUUID(), one, addAmount));
    }

    static List<ItemStack> splitToVanillaStacks(ItemStack proto, int total) {
        return InventoryDrops.splitToStacks(proto, total);
    }

    static List<ItemStack> applySmeltMapping(List<ItemStack> raw, Map<Material, Material> map) {
        if (map.isEmpty()) {
            return raw;
        }
        List<ItemStack> out = new ArrayList<>(raw.size());
        for (ItemStack s : raw) {
            Material dst = map.get(s.getType());
            if (dst != null && dst != s.getType()) {
                out.add(ItemStack.of(dst, s.getAmount()));
            } else {
                out.add(s);
            }
        }
        return out;
    }

}
