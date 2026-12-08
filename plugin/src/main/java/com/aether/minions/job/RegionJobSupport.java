package com.aether.minions.job;

import com.aether.item.CustomBlockRegistry;
import com.aether.minions.api.event.MinionWorkPreEvent;
import com.aether.runtime.spatial.BlockPos;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.config.JobSpec;
import com.aether.minions.config.MainConfig;
import com.aether.minions.hook.AetherChestsBridge;
import com.aether.protection.ProtectionService;
import com.aether.minions.hook.WorthService;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Container;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Shared Folia/Paper region-thread helper used by world-mutating {@link JobStrategy} classes
 * to handle protection probes, AetherChests / vanilla container I/O, drop smelting/pre-selling,
 * and overflow drop cooldowns cleanly without duplicating logic.
 */
public final class RegionJobSupport {

    public static final NamespacedKey NOT_COLLECT_KEY = new NamespacedKey("aetherminions", "not_collect");
    public static final NamespacedKey NOT_COLLECT_UNTIL_MS_KEY = new NamespacedKey("aetherminions", "not_collect_until");

    public record SoldBatchItem(ItemStack prototype, int quantity) {
        public com.aether.economy.pricing.PricingEngineSPI.MarginalItem toMarginal(int slot) {
            return new com.aether.economy.pricing.PricingEngineSPI.MarginalItem(slot, prototype, quantity);
        }
    }

    public record ChestSellResult(int itemsSold, double grossMoney, boolean chestInvalidated, List<SoldBatchItem> soldItems) {
        public static final ChestSellResult EMPTY = new ChestSellResult(0, 0.0, false, List.of());
        public static final ChestSellResult INVALIDATED = new ChestSellResult(0, 0.0, true, List.of());

        public List<com.aether.economy.pricing.PricingEngineSPI.MarginalItem> toMarginalItems() {
            List<com.aether.economy.pricing.PricingEngineSPI.MarginalItem> out = new ArrayList<>(soldItems.size());
            for (int i = 0; i < soldItems.size(); i++) {
                out.add(soldItems.get(i).toMarginal(i));
            }
            return out;
        }

        public List<ItemStack> toRecoveryStacks() {
            List<ItemStack> stacks = new ArrayList<>(soldItems.size());
            for (SoldBatchItem batch : soldItems) {
                int max = Math.max(1, batch.prototype().getMaxStackSize());
                int rem = batch.quantity();
                while (rem > 0) {
                    int take = Math.min(rem, max);
                    stacks.add(batch.prototype().asQuantity(take));
                    rem -= take;
                }
            }
            return stacks;
        }
    }

    public record SaleEntry(ItemStack prototype, int quantity, double gross, java.util.function.BooleanSupplier consume) {}

    public record ChestSalePlan(List<SaleEntry> entries, boolean invalidated, java.util.function.BooleanSupplier stillLinked) {
        public static final ChestSalePlan EMPTY = new ChestSalePlan(List.of(), false, () -> false);
        public static final ChestSalePlan INVALIDATED = new ChestSalePlan(List.of(), true, () -> false);

        public double gross() {
            return entries.stream().mapToDouble(SaleEntry::gross).sum();
        }

        public ChestSellResult consume() {
            if (!stillLinked.getAsBoolean()) return invalidated ? ChestSellResult.INVALIDATED : ChestSellResult.EMPTY;
            List<SoldBatchItem> removed = new ArrayList<>();
            int count = 0;
            double gross = 0;
            for (SaleEntry entry : entries) {
                if (!entry.consume().getAsBoolean()) continue;
                removed.add(new SoldBatchItem(entry.prototype(), entry.quantity()));
                count += entry.quantity();
                gross += entry.gross();
            }
            return new ChestSellResult(count, gross, false, List.copyOf(removed));
        }
    }

    public record DepositResult(
        List<ItemStack> overflow,
        boolean chestInvalidated,
        boolean deniedByProtection,
        @org.jetbrains.annotations.Nullable String denyReason
    ) {
        /** 保留原有两参构造，避免改动全部调用点。 */
        public DepositResult(List<ItemStack> overflow, boolean chestInvalidated) {
            this(overflow, chestInvalidated, false, null);
        }
    }

    public record ProcessedDrops(
        List<ItemStack> remainingDrops,
        boolean chestInvalidated,
        int preSoldCount,
        double preSoldGross,
        List<ItemStack> preSaleItems
    ) {
    }

    private RegionJobSupport() {
    }

    public static @Nullable World resolveLoadedWorld(@Nullable BlockPos pos) {
        if (Bukkit.getServer() == null || pos == null) {
            return null;
        }
        World world = Bukkit.getWorld(pos.world());
        if (world == null || !world.isChunkLoaded(pos.chunkX(), pos.chunkZ())) {
            return null;
        }
        return world;
    }

    public static boolean isBlockLoaded(World world, int x, int z) {
        return world.isChunkLoaded(x >> 4, z >> 4);
    }

    public static boolean canBreakBlock(JobServices services, MinionSnapshot snapshot, @Nullable Player owner, @Nullable Block block) {
        if (block == null || block.getType().isAir()) {
            return false;
        }
        // Never allow minions to mine/chop/trample placed AetherChests carriers.
        if (AetherChestsBridge.isAetherChest(block.getLocation())) {
            return false;
        }
        if (services.config().main().gameplay().syncProtectionCheckOnWork()) {
            ProtectionService protection = services.protection();
            if (protection == null) {
                return true;
            }
            if (owner != null) {
                return protection.canBreak(owner, block);
            }
            return protection.canBreakOffline(snapshot.ownerId(), block.getLocation());
        }
        return true;
    }

    public static boolean canPlaceBlock(JobServices services, MinionSnapshot snapshot, @Nullable Player owner, @Nullable Block block) {
        if (block == null) {
            return false;
        }
        if (AetherChestsBridge.isAetherChest(block.getLocation())) {
            return false;
        }
        if (services.config().main().gameplay().syncProtectionCheckOnWork()) {
            ProtectionService protection = services.protection();
            if (protection == null) {
                return true;
            }
            if (owner != null) {
                return protection.canPlace(owner, block, block.getLocation());
            }
            return protection.canPlaceOffline(snapshot.ownerId(), block.getLocation());
        }
        return true;
    }

    /**
     * Breaks a vanilla or custom block (CraftEngine/ItemsAdder/Nexo/Oraxen) and collects its drops.
     */
    public static List<ItemStack> breakBlockAndCollectDrops(
        Block block,
        @Nullable String customBlockId,
        ItemStack tool,
        boolean applyPhysics
    ) {
        if (customBlockId != null) {
            List<ItemStack> customDrops = CustomBlockRegistry.resolveDrops(block, tool);
            if (!CustomBlockRegistry.remove(block)) {
                block.setType(Material.AIR, applyPhysics);
            }
            return customDrops != null ? customDrops : List.of();
        }
        List<ItemStack> vanillaDrops = new ArrayList<>(block.getDrops(tool));
        block.setType(Material.AIR, applyPhysics);
        return vanillaDrops;
    }

    /** Resolves the effective Bukkit tool for a job: custom player tool if enabled & present, else level default hand tool. */
    public static ItemStack resolveEffectiveTool(
        MinionSnapshot snapshot,
        JobSpec.JobLevelSpec level,
        JobServices services
    ) {
        if (services.config().main().gameplay().tools().enabled() && snapshot.hasCustomTool()) {
            ItemStack custom = ToolSupport.deserializeTool(snapshot.customToolBytes());
            if (custom != null && !custom.getType().isAir()) {
                return custom;
            }
        }
        var itemFactory = services.itemFactory();
        return itemFactory != null
            ? itemFactory.toBukkit(level.handTool(), snapshot.ownerId(), snapshot.ownerName())
            : ItemStack.empty();
    }

    public static boolean isSupportedChestBlock(@Nullable Block block) {
        if (block == null) {
            return false;
        }
        if (block.getState(false) instanceof Container) {
            return true;
        }
        return AetherChestsBridge.isUsableChest(block.getLocation());
    }

    public static boolean firePreWorkEvent(
        MinionSnapshot snapshot,
        List<Block> blocks,
        List<LivingEntity> entities,
        List<Item> groundItems
    ) {
        if (Bukkit.getServer() == null) {
            return true;
        }
        if (MinionWorkPreEvent.getHandlerList().getRegisteredListeners().length == 0) {
            return true;
        }
        MinionWorkPreEvent event = new MinionWorkPreEvent(snapshot, blocks, entities, groundItems);
        Bukkit.getPluginManager().callEvent(event);
        return !event.isCancelled();
    }

    /**
     * Applies pre-chest auto-smelt, pre-chest auto-sell, and linked-chest insertion in configured order,
     * reporting remaining drops + chest validity + any pre-sold revenue back to the actor shard.
     */
    public static ProcessedDrops processProducedDrops(
        JobServices services,
        World world,
        MinionSnapshot snapshot,
        JobSpec job,
        JobSpec.JobLevelSpec level,
        @Nullable Player owner,
        List<ItemStack> rawDrops
    ) {
        if (rawDrops == null || rawDrops.isEmpty()) {
            return new ProcessedDrops(List.of(), false, 0, 0.0, List.of());
        }
        MainConfig.GameplaySettings gameplay = services.config().main().gameplay();
        List<ItemStack> working = new ArrayList<>(rawDrops.size());
        for (ItemStack s : rawDrops) {
            if (s != null && s.getType() != Material.AIR && s.getAmount() > 0) {
                working.add(s);
            }
        }
        if (working.isEmpty()) {
            return new ProcessedDrops(List.of(), false, 0, 0.0, List.of());
        }

        boolean effectiveAutoSmelt = level.autoSmelt()
            || UpgradeModuleService.hasAutoSmelt(snapshot);
        if (effectiveAutoSmelt && gameplay.smeltBeforeChest()) {
            working = applySmeltMapping(working, services.config().smeltMap());
        }

        List<ItemStack> preSaleItems = new ArrayList<>();
        int preSoldCount = 0;
        double preSoldGross = 0.0;
        boolean effectiveAutoSell = level.autoSell()
            || UpgradeModuleService.hasAutoSell(snapshot);
        if (effectiveAutoSell && gameplay.sellBeforeChest() && services.worth().available() && Bukkit.getServer() != null) {
            OfflinePlayer seller = owner != null ? owner : Bukkit.getOfflinePlayer(snapshot.ownerId());
            WorthService worth = services.worth();
            List<ItemStack> unsold = new ArrayList<>();
            for (ItemStack stack : working) {
                double unit = worth.unitPrice(stack, seller);
                if (unit > 0.0) {
                    preSaleItems.add(stack);
                    preSoldCount += stack.getAmount();
                    preSoldGross += unit * stack.getAmount();
                } else {
                    unsold.add(stack);
                }
            }
            working = unsold;
        }

        Player depositOwner = owner != null
            ? owner
            : (Bukkit.getServer() != null ? Bukkit.getPlayer(snapshot.ownerId()) : null);
        DepositResult chestResult = tryDepositLinkedChestWithStatus(
            services,
            world,
            snapshot.linkedChest(),
            depositOwner,
            snapshot.ownerId(),
            working
        );
        // 保护检查拒绝时必须有痕迹：否则玩家只看到「箱子永远不进货」，
        // 完全无法判断是被领地/箱子锁拒绝、区块未加载还是箱子类型不支持。
        if (chestResult.deniedByProtection()) {
            services.appendLog(new com.aether.minions.api.model.MinionLogEntry(
                snapshot.id(),
                snapshot.ownerId(),
                snapshot.ownerId(),
                "Storage",
                com.aether.minions.api.model.MinionLogType.DEPOSIT_BLOCKED,
                "blocked by " + (chestResult.denyReason() == null ? "protection" : chestResult.denyReason()),
                System.currentTimeMillis()
            ));
        }
        return new ProcessedDrops(chestResult.overflow(), chestResult.chestInvalidated(), preSoldCount, preSoldGross, preSaleItems);
    }

    public static List<ItemStack> tryDepositLinkedChest(
        JobServices services,
        World world,
        @Nullable BlockPos chestPos,
        @Nullable Player owner,
        List<ItemStack> drops
    ) {
        return tryDepositLinkedChestWithStatus(services, world, chestPos, owner, drops).overflow();
    }

    public static DepositResult tryDepositLinkedChestWithStatus(
        JobServices services,
        World world,
        @Nullable BlockPos chestPos,
        @Nullable Player owner,
        List<ItemStack> drops
    ) {
        return tryDepositLinkedChestWithStatus(services, world, chestPos, owner, owner != null ? owner.getUniqueId() : null, drops);
    }

    public static DepositResult tryDepositLinkedChestWithStatus(
        JobServices services,
        World world,
        @Nullable BlockPos chestPos,
        @Nullable Player owner,
        @Nullable UUID ownerId,
        List<ItemStack> drops
    ) {
        if (chestPos == null || !world.getName().equalsIgnoreCase(chestPos.world())) {
            return new DepositResult(drops, false);
        }
        if (!world.isChunkLoaded(chestPos.chunkX(), chestPos.chunkZ())) {
            return new DepositResult(drops, false);
        }
        Block chestBlock = world.getBlockAt(chestPos.x(), chestPos.y(), chestPos.z());
        Location chestLoc = chestBlock.getLocation();

        boolean isAetherChest = AetherChestsBridge.isAetherChest(chestLoc);
        boolean isVanillaContainer = !isAetherChest && chestBlock.getState(false) instanceof Container;
        if (!isAetherChest && !isVanillaContainer) {
            return new DepositResult(drops, true);
        }

        if (isAetherChest && !AetherChestsBridge.isUsableChest(chestLoc)) {
            return new DepositResult(drops, true);
        }

        if (services.config().main().gameplay().syncProtectionCheckOnWork()) {
            ProtectionService protection = services.protection();
            if (protection != null) {
                if (owner != null) {
                    com.aether.protection.Verdict verdict =
                        protection.canOpenContainerDetailed(owner, chestBlock, BlockFace.UP);
                    if (!verdict.allowed()) {
                        return new DepositResult(drops, false, true,
                            verdict.culprit() != null ? verdict.culprit() : (verdict.reason() != null ? verdict.reason() : "protection"));
                    }
                } else if (ownerId != null && !protection.canOpenContainerOffline(ownerId, chestLoc)) {
                    return new DepositResult(drops, false, true, "offline-protection");
                }
            }
        }

        if (drops.isEmpty()) {
            return new DepositResult(drops, false);
        }

        if (isAetherChest) {
            AetherChestsBridge.DepositOutcome outcome = AetherChestsBridge.tryDeposit(chestLoc, drops);
            if (outcome.handled()) {
                return new DepositResult(outcome.remainder(), false);
            }
        }

        if (!(chestBlock.getState(false) instanceof Container container)) {
            return new DepositResult(drops, !isAetherChest);
        }
        Inventory inv = container.getInventory();
        List<ItemStack> overflow = new ArrayList<>();
        for (ItemStack drop : drops) {
            if (drop == null || drop.getType() == Material.AIR || drop.getAmount() <= 0) {
                continue;
            }
            Map<Integer, ItemStack> left = inv.addItem(drop.clone());
            if (!left.isEmpty()) {
                overflow.addAll(left.values());
            }
        }
        return new DepositResult(overflow, false);
    }

    public static ChestSalePlan quoteLinkedChest(
        JobServices services,
        World world,
        @Nullable BlockPos chestPos,
        @Nullable Player owner,
        JobSpec job,
        OfflinePlayer seller
    ) {
        if (chestPos == null || !world.getName().equalsIgnoreCase(chestPos.world())) {
            return ChestSalePlan.EMPTY;
        }
        if (!world.isChunkLoaded(chestPos.chunkX(), chestPos.chunkZ())) {
            return ChestSalePlan.EMPTY;
        }
        Block chestBlock = world.getBlockAt(chestPos.x(), chestPos.y(), chestPos.z());
        Location chestLoc = chestBlock.getLocation();

        boolean isAetherChest = AetherChestsBridge.isAetherChest(chestLoc);
        boolean isVanillaContainer = !isAetherChest && chestBlock.getState(false) instanceof Container;
        if (!isAetherChest && !isVanillaContainer) {
            return ChestSalePlan.INVALIDATED;
        }
        if (isAetherChest && !AetherChestsBridge.isUsableChest(chestLoc)) {
            return ChestSalePlan.INVALIDATED;
        }

        if (services.config().main().gameplay().syncProtectionCheckOnWork()) {
            ProtectionService protection = services.protection();
            if (protection != null) {
                if (owner != null) {
                    if (!protection.canOpenContainer(owner, chestBlock, BlockFace.UP)) {
                        return ChestSalePlan.EMPTY;
                    }
                } else if (seller != null && !protection.canOpenContainerOffline(seller.getUniqueId(), chestLoc)) {
                    return ChestSalePlan.EMPTY;
                }
            }
        }

        WorthService worth = services.worth();
        if (isAetherChest) {
            return AetherChestsBridge.quoteContents(chestLoc, job, seller, worth);
        }

        if (!(chestBlock.getState(false) instanceof Container container)) {
            return ChestSalePlan.INVALIDATED;
        }
        Inventory inv = container.getInventory();
        List<SaleEntry> entries = new ArrayList<>();
        for (int index = 0; index < inv.getSize(); index++) {
            ItemStack stack = inv.getItem(index);
            if (stack == null || stack.getType().isAir() || stack.getAmount() <= 0
                    || !job.isTargetAllowed(stack.getType().name())) continue;
            double gross = worth.unitPrice(stack, seller) * stack.getAmount();
            if (gross <= 0 || !Double.isFinite(gross)) continue;
            int slot = index;
            int qty = stack.getAmount();
            ItemStack expected = stack.clone();
            entries.add(new SaleEntry(expected.asOne(), qty, gross, () -> {
                if (!(chestBlock.getState(false) instanceof Container live)) return false;
                Inventory inventory = live.getInventory();
                if (slot >= inventory.getSize() || !expected.equals(inventory.getItem(slot))) return false;
                inventory.setItem(slot, null);
                return true;
            }));
        }
        return new ChestSalePlan(List.copyOf(entries), false,
                () -> world.isChunkLoaded(chestPos.chunkX(), chestPos.chunkZ()));
    }

    public static void dropItemsAtPosition(BlockPos pos, List<ItemStack> items, long collectCooldownMs) {
        World world = resolveLoadedWorld(pos);
        if (world == null || items == null || items.isEmpty()) {
            return;
        }
        Location dropLoc = pos.toCenterLocation();
        if (dropLoc == null) {
            return;
        }
        long untilMs = collectCooldownMs > 0L ? System.currentTimeMillis() + collectCooldownMs : 0L;
        for (ItemStack raw : items) {
            if (raw == null || raw.getType() == Material.AIR || raw.getAmount() <= 0) {
                continue;
            }
            int maxStack = Math.max(1, raw.getMaxStackSize());
            int rem = raw.getAmount();
            while (rem > 0) {
                int chunk = Math.min(rem, maxStack);
                ItemStack copy = raw.clone();
                copy.setAmount(chunk);
                rem -= chunk;
                Item entity = world.dropItemNaturally(dropLoc, copy);
                if (untilMs > 0L) {
                    markNotCollectibleFor(entity, untilMs);
                }
            }
        }
    }

    public static List<ItemStack> applySmeltMapping(List<ItemStack> raw, Map<Material, Material> map) {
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

    public static boolean isNotCollectible(Item item) {
        PersistentDataContainer pdc = item.getPersistentDataContainer();
        if (pdc.has(NOT_COLLECT_KEY, PersistentDataType.BYTE)) {
            return true;
        }
        Long until = pdc.get(NOT_COLLECT_UNTIL_MS_KEY, PersistentDataType.LONG);
        if (until == null) {
            return false;
        }
        if (System.currentTimeMillis() < until) {
            return true;
        }
        pdc.remove(NOT_COLLECT_UNTIL_MS_KEY);
        return false;
    }

    public static void markNotCollectible(Item item) {
        item.getPersistentDataContainer().set(NOT_COLLECT_KEY, PersistentDataType.BYTE, (byte) 1);
    }

    public static void markNotCollectibleTemporarily(Item item, long durationMs) {
        if (durationMs <= 0L) {
            return;
        }
        markNotCollectibleFor(item, System.currentTimeMillis() + durationMs);
    }

    private static void markNotCollectibleFor(Item item, long untilEpochMs) {
        item.getPersistentDataContainer().set(NOT_COLLECT_UNTIL_MS_KEY, PersistentDataType.LONG, untilEpochMs);
    }
}
