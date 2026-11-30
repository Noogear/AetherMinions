package com.aether.minions.actor;
import com.aether.minions.api.appearance.ItemTemplateSpec;
import com.aether.minions.api.appearance.MinionSkinSpec;
import com.aether.minions.api.appearance.SkinSource;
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
import com.aether.common.metrics.SlidingSalesTracker;
import com.aether.common.format.NumberFormatUtil;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import com.aether.minions.appearance.ItemFactory;
import com.aether.minions.appearance.SkinService;
import com.aether.minions.config.JobSpec;
import com.aether.minions.config.MainConfig;
import com.aether.config.paper.MessageBundle;
import com.aether.minions.config.MinionPoseSpec;
import com.aether.minions.config.PluginConfig;
import com.aether.minions.config.SkinsConfig;
import com.aether.minions.job.JobServices;
import com.aether.minions.job.JobStrategy;
import com.aether.minions.job.RegionJobSupport;
import com.aether.minions.packet.AnimationStyle;
import com.aether.packet.EntityIdAllocator;
import com.aether.minions.packet.MinionSceneNode;
import com.aether.packet.PacketInteractionRouter;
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
 * Storage, smelting, selling, and upgrade operations extracted from {@link MinionActor}.
 */
final class MinionStorageAndEconomyOps {

    private final MinionActor actor;

    MinionStorageAndEconomyOps(MinionActor actor) {
        this.actor = actor;
    }

    public List<ItemStack> takeStorageEntry(UUID entryId, int maxUnits) {
        if (maxUnits <= 0) {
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
            } else {
                actor.storage.set(i, new MinionStorageEntry(entry.entryId(), entry.prototype(), remaining));
            }
            actor.publishChange(true);
            return splitToVanillaStacks(entry.prototype(), take);
        }
        return List.of();
    }

    public List<ItemStack> takeAllStorage() {
        if (actor.storage.isEmpty()) {
            return List.of();
        }
        List<ItemStack> out = new ArrayList<>();
        for (MinionStorageEntry entry : actor.storage) {
            out.addAll(splitToVanillaStacks(entry.prototype(), entry.amount()));
        }
        actor.storage.clear();
        actor.publishChange(true);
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
        JobSpec job = actor.resolveJobSpec();
        int cap = job != null ? job.levelConfig(actor.level).maxStorage() : Integer.MAX_VALUE;
        insertIntoStorage(leftovers, Math.max(cap, totalStoredItems() + totalLeft));
        actor.publishChange(true);
    }

    public int smeltStorage() {
        Map<Material, Material> smeltMap = actor.services.config().smeltMap();
        if (actor.storage.isEmpty() || smeltMap.isEmpty()) {
            return 0;
        }
        int smeltedCount = 0;
        List<MinionStorageEntry> rebuilt = new ArrayList<>(actor.storage.size());
        for (MinionStorageEntry entry : actor.storage) {
            Material result = smeltMap.get(entry.prototype().getType());
            if (result != null && result != entry.prototype().getType()) {
                smeltedCount += entry.amount();
                mergeEntry(rebuilt, new ItemStack(result, 1), entry.amount());
            } else {
                mergeEntry(rebuilt, entry.prototype(), entry.amount());
            }
        }
        if (smeltedCount > 0) {
            actor.storage.clear();
            actor.storage.addAll(rebuilt);
            actor.publishChange(true);
        }
        return smeltedCount;
    }

    public int dropAllStorage(UUID actorId, String actorName) {
        if (actor.storage.isEmpty()) {
            return 0;
        }
        int totalCount = 0;
        List<ItemStack> drops = new ArrayList<>(actor.storage.size());
        for (MinionStorageEntry entry : actor.storage) {
            totalCount += entry.amount();
            drops.addAll(splitToVanillaStacks(entry.prototype(), entry.amount()));
        }
        actor.storage.clear();
        actor.publishChange(true);
        actor.syncVisualAndAlertState(actor.services.config().main(), actor.resolveLevelSpec());
        if (totalCount > 0) {
            actor.log(actorId, actorName, MinionLogType.DROP, String.valueOf(totalCount));
            if (actor.services.regionDispatcher() != null) {
                List<ItemStack> payload = List.copyOf(drops);
                JobSpec job = actor.resolveJobSpec();
                long cooldownMs = job != null ? job.extras().collectorOverflowCooldownMs() : 10_000L;
                actor.services.regionDispatcher().submitChunkTask(
                    actor.position,
                    () -> RegionJobSupport.dropItemsAtPosition(actor.position, payload, cooldownMs)
                );
            }
        }
        return totalCount;
    }

    public MinionActor.SellSummary sellSingleEntry(UUID entryId, UUID actorId, String actorName, OfflinePlayer seller) {
        if (actor.storage.isEmpty()) {
            return MinionActor.SellSummary.EMPTY;
        }
        JobSpec job = actor.resolveJobSpec();
        if (job == null) {
            return MinionActor.SellSummary.EMPTY;
        }
        JobSpec.JobLevelSpec lv = job.levelConfig(actor.level);
        for (int i = 0; i < actor.storage.size(); i++) {
            MinionStorageEntry entry = actor.storage.get(i);
            if (!entry.entryId().equals(entryId)) {
                continue;
            }
            if (!job.isTargetAllowed(entry.prototype().getType().name())) {
                return MinionActor.SellSummary.EMPTY;
            }
            double unitPrice = actor.services.worth().unitPrice(entry.prototype(), seller);
            if (unitPrice <= 0.0) {
                return MinionActor.SellSummary.EMPTY;
            }
            double gross = unitPrice * entry.amount();
            MinionActor.SellSummary summary = finalizeEconomySale(entry.amount(), gross, lv);
            if (summary.itemsSold() > 0) {
                actor.storage.remove(i);
                actor.publishChange(true);
                actor.syncVisualAndAlertState(actor.services.config().main(), lv);
                actor.log(actorId, actorName, MinionLogType.SELL, summary.itemsSold() + " -> " + actor.formatNumber(summary.netMoney()));
            }
            return summary;
        }
        return MinionActor.SellSummary.EMPTY;
    }

    public MinionActor.SellSummary sellAllStorage(UUID actorId, String actorName, OfflinePlayer seller) {
        if (actor.storage.isEmpty()) {
            return MinionActor.SellSummary.EMPTY;
        }
        JobSpec job = actor.resolveJobSpec();
        if (job == null) {
            return MinionActor.SellSummary.EMPTY;
        }
        JobSpec.JobLevelSpec lv = job.levelConfig(actor.level);
        double gross = 0.0;
        int itemsSold = 0;
        List<MinionStorageEntry> kept = new ArrayList<>();

        for (MinionStorageEntry entry : actor.storage) {
            if (!job.isTargetAllowed(entry.prototype().getType().name())) {
                kept.add(entry);
                continue;
            }
            double unitPrice = actor.services.worth().unitPrice(entry.prototype(), seller);
            if (unitPrice > 0.0) {
                itemsSold += entry.amount();
                gross += unitPrice * entry.amount();
            } else {
                kept.add(entry);
            }
        }
        if (itemsSold <= 0 || gross <= 0.0) {
            return MinionActor.SellSummary.EMPTY;
        }

        actor.storage.clear();
        actor.storage.addAll(kept);
        MinionActor.SellSummary summary = finalizeEconomySale(itemsSold, gross, lv);
        if (summary.itemsSold() > 0) {
            actor.publishChange(true);
            actor.syncVisualAndAlertState(actor.services.config().main(), lv);
            actor.log(actorId, actorName, MinionLogType.SELL, summary.itemsSold() + " -> " + actor.formatNumber(summary.netMoney()));
        }
        return summary;
    }

    public MinionActor.UpgradeResult upgrade(Player actorPlayer) {
        JobSpec job = actor.resolveJobSpec();
        if (job == null) {
            return new MinionActor.UpgradeResult(false, "error-job-missing", actor.level, 0.0);
        }
        JobSpec.JobLevelSpec next = job.nextLevelConfig(actor.level);
        if (next == null) {
            return new MinionActor.UpgradeResult(false, "upgrade-max-level", actor.level, 0.0);
        }
        double price = next.upgradePrice();
        if (price > 0.0) {
            if (!actor.services.economy().isAvailable() || !actor.services.economy().withdraw(actorPlayer, price)) {
                return new MinionActor.UpgradeResult(false, "upgrade-no-money", actor.level, price);
            }
        }
        int previous = actor.level;
        actor.level = next.level();
        if (actor.services.config().main().gameplay().refillHungerOnUpgrade()) {
            actor.hunger = next.maxHunger();
        } else {
            actor.hunger = Math.min(actor.hunger, next.maxHunger());
        }
        actor.recompileTickState(actor.services.config());
        actor.applyEquipmentToSceneNode();
        actor.publishChange(true);
        actor.syncVisualAndAlertState(actor.services.config().main(), next);
        actor.services.dispatchEvent(new MinionUpgradeEvent(actorPlayer, actor.cachedSnapshot, previous, actor.level, price));
        actor.log(actorPlayer.getUniqueId(), actorPlayer.getName(), MinionLogType.UPGRADE, previous + " -> " + actor.level);
        return new MinionActor.UpgradeResult(true, "minion-upgraded", actor.level, price);
    }

    public void applySkin(UUID actorId, String actorName, @Nullable String nextSkinId) {
        actor.skinId = nextSkinId;
        actor.recompileTickState(actor.services.config());
        actor.resolveAndApplySceneAppearance();
        actor.publishChange(false);
        actor.log(actorId, actorName, MinionLogType.SKIN_CHANGE, nextSkinId != null ? nextSkinId : "DEFAULT");
    }

    public void refreshAppearanceOnReload() {
        JobSpec job = actor.resolveJobSpec();
        if (job != null) {
            actor.jobId = job.id();
        }
        actor.resolveAndApplySceneAppearance();
        actor.publishChange(false);
    }

    public MinionStorage.StoredMinion toStoredMinion() {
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
            List.copyOf(actor.upgrades)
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
        return Math.max(0, lv.maxStorage() - totalStoredItems());
    }

    List<ItemStack> sellDirectStacksReturningRemainder(List<ItemStack> stacks, JobSpec.JobLevelSpec lv) {
        OfflinePlayer seller = Bukkit.getServer() != null ? Bukkit.getOfflinePlayer(actor.ownerId) : null;
        if (seller == null || !actor.services.economy().isAvailable()) {
            return stacks;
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
        if (itemsSold > 0 && gross > 0.0) {
            finalizeEconomySale(itemsSold, gross, lv);
        }
        return unsold;
    }

    MinionActor.SellSummary finalizeEconomySale(int itemsSold, double gross, JobSpec.JobLevelSpec lv) {
        if (!actor.services.economy().isAvailable() || Bukkit.getServer() == null) {
            return MinionActor.SellSummary.EMPTY;
        }
        OfflinePlayer seller = Bukkit.getOfflinePlayer(actor.ownerId);
        double taxPct = Math.max(0.0, Math.min(100.0, lv.taxPercent()));
        double taxed = gross * (1.0 - (taxPct / 100.0));
        double net = taxed * Math.max(0.0, lv.sellMultiplier());
        if (net <= 0.0) {
            return MinionActor.SellSummary.EMPTY;
        }
        actor.services.economy().deposit(seller, net);
        long windowMs = actor.services.config().main().gameplay().salesWindowSeconds() * 1000L;
        actor.salesTracker.record(System.currentTimeMillis(), windowMs, itemsSold, net);
        var notifier = actor.services.sellNotifier();
        if (notifier != null) {
            notifier.recordSale(actor.ownerId, itemsSold, net);
        }
        actor.services.dispatchEvent(new MinionSellEvent(actor.cachedSnapshot, itemsSold, gross, net, taxPct));
        return new MinionActor.SellSummary(itemsSold, gross, net, taxPct);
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
            mergeEntry(actor.storage, stack, add);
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

    static void mergeEntry(List<MinionStorageEntry> list, ItemStack prototype, int addAmount) {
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

    static List<ItemStack> splitToVanillaStacks(ItemStack proto, int total) {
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

    static List<ItemStack> applySmeltMapping(List<ItemStack> raw, Map<Material, Material> map) {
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

}
