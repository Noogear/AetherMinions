package com.aether.minions.hook;

import com.aether.chests.api.AetherChestsAPI;
import com.aether.chests.api.chest.AetherChest;
import com.aether.chests.api.chest.RegularChest;
import com.aether.chests.api.chest.StorageChest;
import com.aether.minions.config.JobSpec;
import com.aether.minions.job.RegionJobSupport.ChestSalePlan;
import com.aether.minions.job.RegionJobSupport.SaleEntry;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Typed integration with the optional AetherChests plugin. */
public final class AetherChestsBridge {

    public static final String PLUGIN_NAME = "AetherChests";
    public static final String BYPASS_OWNER_PERMISSION = "aetherchests.bypass.owner";
    private static final int MAX_STORAGE_SELL_BATCH = 65_536;

    public record DepositOutcome(boolean handled, List<ItemStack> remainder) {
        public static DepositOutcome notHandled(List<ItemStack> drops) {
            return new DepositOutcome(false, drops);
        }
    }


    private AetherChestsBridge() {
    }

    public static boolean isPluginEnabled() {
        return Bukkit.getServer() != null && Bukkit.getPluginManager().isPluginEnabled(PLUGIN_NAME);
    }

    public static boolean isAetherChest(@Nullable Location location) {
        return resolveRawChest(location) != null;
    }

    public static boolean isUsableChest(@Nullable Location location) {
        return resolveValidBacking(resolveRawChest(location)) != null;
    }

    public static long readContentRevision(@Nullable Location location) {
        var backing = resolveValidBacking(resolveRawChest(location));
        return backing == null ? -1L : backing.contentRevision();
    }

    public static boolean canAccess(@Nullable OfflinePlayer accessor, @Nullable Location location) {
        if (accessor == null || location == null) {
            return true;
        }
        if (accessor instanceof Player online && online.hasPermission(BYPASS_OWNER_PERMISSION)) {
            return true;
        }
        return canAccessOffline(accessor.getUniqueId(), location);
    }

    public static boolean canAccessOffline(@Nullable UUID playerId, @Nullable Location location) {
        if (playerId == null || location == null) {
            return false;
        }
        var chest = resolveRawChest(location);
        var backing = resolveValidBacking(chest);
        return chest == null || (backing != null ? backing : chest).isOwnedBy(playerId);
    }

    public static DepositOutcome tryDeposit(@Nullable Location location, List<ItemStack> drops) {
        if (location == null || drops.isEmpty()) {
            return DepositOutcome.notHandled(drops);
        }
        AetherChest chest = resolveRawChest(location);
        if (chest == null) {
            return DepositOutcome.notHandled(drops);
        }
        AetherChest backing = resolveValidBacking(chest);
        if (backing == null) {
            return new DepositOutcome(true, drops);
        }
        List<ItemStack> sanitized = new ArrayList<>(drops.size());
        for (ItemStack drop : drops) {
            if (drop != null && drop.getType() != Material.AIR && drop.getAmount() > 0) {
                sanitized.add(drop.clone());
            }
        }
        if (sanitized.isEmpty()) {
            return new DepositOutcome(true, List.of());
        }
        Map<Integer, ItemStack> overflow = backing.addItems(sanitized.toArray(ItemStack[]::new));
        backing.markDirty();
        return new DepositOutcome(true, overflow.values().stream()
                .filter(item -> item != null && !item.getType().isAir() && item.getAmount() > 0)
                .toList());
    }

    public static ChestSalePlan quoteContents(Location location, JobSpec job, OfflinePlayer seller, WorthService worth) {
        AetherChest chest = resolveRawChest(location);
        if (chest == null) return ChestSalePlan.INVALIDATED;
        AetherChest backing = resolveValidBacking(chest);
        if (backing == null) return ChestSalePlan.INVALIDATED;

        List<SaleEntry> entries = new ArrayList<>();
        if (backing instanceof StorageChest storage) {
            ItemStack stored = storage.getStoredItem();
            BigInteger amount = storage.getAmount();
            if (stored == null || stored.getType().isAir() || amount == null || amount.signum() <= 0
                    || !job.isTargetAllowed(stored.getType().name())) return ChestSalePlan.EMPTY;

            int count = amount.min(BigInteger.valueOf(MAX_STORAGE_SELL_BATCH)).intValue();
            var stack = stored.clone();
            stack.setAmount(count);
            double gross = worth.unitPrice(stored, seller) * count;
            if (gross <= 0 || !Double.isFinite(gross)) return ChestSalePlan.EMPTY;
            entries.add(new SaleEntry(stack, gross, () -> storage.consumeForSale(stack, count)));
        } else if (backing instanceof RegularChest regular) {
            Inventory[] pages = regular.getPages();
            if (pages == null) return ChestSalePlan.EMPTY;
            for (int pageIndex = 0; pageIndex < pages.length; pageIndex++) {
                Inventory page = pages[pageIndex];
                if (page == null) continue;
                int usableSlots = Math.min(page.getSize(), regular.getUsablePageSize(pageIndex));
                for (int i = 0; i < usableSlots; i++) {
                    ItemStack stack = page.getItem(i);
                    if (stack == null || stack.getType().isAir() || stack.getAmount() <= 0
                            || !job.isTargetAllowed(stack.getType().name())) continue;
                    double gross = worth.unitPrice(stack, seller) * stack.getAmount();
                    if (gross <= 0 || !Double.isFinite(gross)) continue;
                    int slot = i;
                    int pageNumber = pageIndex;
                    ItemStack expected = stack.clone();
                    entries.add(new SaleEntry(expected, gross, () -> regular.consumeSlotForSale(pageNumber, slot, expected, expected.getAmount())));
                }
            }
        }
        return new ChestSalePlan(List.copyOf(entries), false,
                () -> resolveValidBacking(resolveRawChest(location)) == backing);
    }

    public static double quoteUnitPrice(@Nullable ItemStack item, @Nullable OfflinePlayer seller) {
        if (item == null || item.getType().isAir() || !isPluginEnabled()) {
            return 0.0;
        }
        var provider = AetherChestsAPI.getPriceProvider();
        if (provider == null) {
            return 0.0;
        }
        var single = item.asOne();
        return provider.quoteSell(seller, single).filter(quote -> quote.consumedAmount() > 0
                && quote.totalPrice().signum() > 0)
                .map(quote -> quote.totalPrice().divide(BigDecimal.valueOf(quote.consumedAmount()),
                        6, RoundingMode.HALF_UP).doubleValue()).orElse(0.0);
    }

    private static @Nullable AetherChest resolveRawChest(@Nullable Location location) {
        if (location == null || location.getWorld() == null || !isPluginEnabled()) {
            return null;
        }
        return AetherChestsAPI.getChest(location);
    }

    private static @Nullable AetherChest resolveValidBacking(@Nullable AetherChest chest) {
        if (chest == null || chest.isRemoved()) {
            return null;
        }
        var backing = chest.resolveBackingChest();
        if (backing == null || backing.isRemoved()
                || backing == chest && chest.getChestType() == com.aether.chests.api.chest.ChestType.LINKED_CHEST) {
            return null;
        }
        return backing;
    }
}
