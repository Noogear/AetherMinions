package com.aether.minions.hook;

import com.aether.minions.config.JobSpec;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Zero-hard-dependency {@link MethodHandle} bridge for {@code AetherChestsAPI} supporting
 * {@code RegularChest}, {@code StorageChest} ({@link BigInteger}-backed units),
 * {@code LinkedChest} proxies, offline UUID ownership checks, and shared {@code PriceProvider} quotes.
 */
public final class AetherChestsBridge {

    public static final String PLUGIN_NAME = "AetherChests";
    public static final String BYPASS_OWNER_PERMISSION = "aetherchests.bypass.owner";
    private static final int MAX_STORAGE_SELL_BATCH = 65_536;

    public record DepositOutcome(boolean handled, List<ItemStack> remainder) {
        public static DepositOutcome notHandled(List<ItemStack> drops) {
            return new DepositOutcome(false, drops);
        }
    }

    public record SellOutcome(boolean handled, int itemsSold, double grossMoney) {
        public static final SellOutcome NOT_HANDLED = new SellOutcome(false, 0, 0.0);
    }

    private static volatile @Nullable Handles cachedHandles;
    private static volatile boolean lookupFailed;

    private AetherChestsBridge() {
    }

    public static boolean isPluginEnabled() {
        return Bukkit.getServer() != null && Bukkit.getPluginManager().isPluginEnabled(PLUGIN_NAME);
    }

    public static void invalidateCache() {
        cachedHandles = null;
        lookupFailed = false;
    }

    public static boolean isAetherChest(@Nullable Location location) {
        return resolveRawChest(location) != null;
    }

    public static boolean isUsableChest(@Nullable Location location) {
        Handles h = resolveHandles();
        Object chest = resolveRawChest(h, location);
        if (h == null || chest == null) {
            return false;
        }
        return resolveValidBacking(h, chest) != null;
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
        Handles h = resolveHandles();
        Object chest = resolveRawChest(h, location);
        if (h == null || chest == null) {
            return true;
        }
        Object target = resolveValidBacking(h, chest);
        if (target == null) {
            target = chest;
        }
        try {
            if (h.isOwnedBy != null && h.abstractChestClass != null && h.abstractChestClass.isInstance(target)) {
                return (boolean) h.isOwnedBy.invoke(target, playerId);
            }
            Object placer = h.getPlacer.invoke(target);
            if (placer instanceof UUID placerId) {
                return placerId.equals(playerId);
            }
            return true;
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static DepositOutcome tryDeposit(@Nullable Location location, List<ItemStack> drops) {
        if (location == null || drops.isEmpty()) {
            return DepositOutcome.notHandled(drops);
        }
        Handles h = resolveHandles();
        Object chest = resolveRawChest(h, location);
        if (h == null || chest == null) {
            return DepositOutcome.notHandled(drops);
        }
        Object backing = resolveValidBacking(h, chest);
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
        try {
            ItemStack[] payload = sanitized.toArray(ItemStack[]::new);
            @SuppressWarnings("unchecked")
            Map<Integer, ItemStack> overflowMap = (Map<Integer, ItemStack>) h.addItems.invoke(backing, payload);
            h.markDirty.invoke(backing);
            if (overflowMap == null || overflowMap.isEmpty()) {
                return new DepositOutcome(true, List.of());
            }
            List<ItemStack> remainder = new ArrayList<>(overflowMap.size());
            for (ItemStack rem : overflowMap.values()) {
                if (rem != null && rem.getType() != Material.AIR && rem.getAmount() > 0) {
                    remainder.add(rem);
                }
            }
            return new DepositOutcome(true, remainder);
        } catch (Throwable ignored) {
            return DepositOutcome.notHandled(drops);
        }
    }

    public static SellOutcome sellContents(
        @Nullable Location location,
        JobSpec job,
        OfflinePlayer seller,
        WorthService worth
    ) {
        if (location == null) {
            return SellOutcome.NOT_HANDLED;
        }
        Handles h = resolveHandles();
        Object chest = resolveRawChest(h, location);
        if (h == null || chest == null) {
            return SellOutcome.NOT_HANDLED;
        }
        Object backing = resolveValidBacking(h, chest);
        if (backing == null) {
            return new SellOutcome(true, 0, 0.0);
        }

        try {
            if (h.storageChestClass != null && h.storageChestClass.isInstance(backing)) {
                ItemStack stored = (ItemStack) h.storageGetStoredItem.invoke(backing);
                BigInteger amount = (BigInteger) h.storageGetAmount.invoke(backing);
                if (stored == null || stored.getType() == Material.AIR || amount == null || amount.signum() <= 0) {
                    return new SellOutcome(true, 0, 0.0);
                }
                if (!job.isTargetAllowed(stored.getType().name())) {
                    return new SellOutcome(true, 0, 0.0);
                }
                ItemStack quoteProbe = stored.clone();
                quoteProbe.setAmount(1);
                double unitPrice = worth.unitPrice(quoteProbe, seller);
                if (unitPrice <= 0.0) {
                    return new SellOutcome(true, 0, 0.0);
                }
                int batch = amount.min(BigInteger.valueOf(MAX_STORAGE_SELL_BATCH)).intValue();
                if (batch <= 0) {
                    return new SellOutcome(true, 0, 0.0);
                }
                h.removeItem.invoke(backing, batch, quoteProbe);
                h.markDirty.invoke(backing);
                return new SellOutcome(true, batch, unitPrice * batch);
            }

            Inventory[] pages = (Inventory[]) h.getPages.invoke(backing);
            if (pages == null || pages.length == 0) {
                return new SellOutcome(true, 0, 0.0);
            }
            int sold = 0;
            double gross = 0.0;
            for (Inventory page : pages) {
                if (page == null) {
                    continue;
                }
                for (int i = 0; i < page.getSize(); i++) {
                    ItemStack stack = page.getItem(i);
                    if (stack == null || stack.getType() == Material.AIR || stack.getAmount() <= 0) {
                        continue;
                    }
                    if (!job.isTargetAllowed(stack.getType().name())) {
                        continue;
                    }
                    double unitPrice = worth.unitPrice(stack, seller);
                    if (unitPrice <= 0.0) {
                        continue;
                    }
                    int count = stack.getAmount();
                    sold += count;
                    gross += unitPrice * count;
                    page.setItem(i, null);
                }
            }
            if (sold > 0) {
                h.markDirty.invoke(backing);
            }
            return new SellOutcome(true, sold, gross);
        } catch (Throwable ignored) {
            return SellOutcome.NOT_HANDLED;
        }
    }

    public static double quoteUnitPrice(@Nullable ItemStack item, @Nullable OfflinePlayer seller) {
        if (item == null || item.getType() == Material.AIR) {
            return 0.0;
        }
        Handles h = resolveHandles();
        if (h == null || h.getPriceProvider == null || h.quoteSell == null) {
            return 0.0;
        }
        try {
            Object provider = h.getPriceProvider.invoke();
            if (provider == null) {
                return 0.0;
            }
            ItemStack single = item.clone();
            single.setAmount(1);
            @SuppressWarnings("unchecked")
            Optional<?> quoteOpt = (Optional<?>) h.quoteSell.invoke(provider, seller, single);
            if (quoteOpt == null || quoteOpt.isEmpty()) {
                return 0.0;
            }
            Object quote = quoteOpt.get();
            BigDecimal total = (BigDecimal) h.saleQuoteTotalPrice.invoke(quote);
            int consumed = (int) h.saleQuoteConsumed.invoke(quote);
            if (total == null || total.signum() <= 0 || consumed <= 0) {
                return 0.0;
            }
            if (consumed == 1) {
                return total.doubleValue();
            }
            return total.divide(BigDecimal.valueOf(consumed), 6, RoundingMode.HALF_UP).doubleValue();
        } catch (Throwable ignored) {
            return 0.0;
        }
    }

    private static @Nullable Object resolveRawChest(@Nullable Location location) {
        return resolveRawChest(resolveHandles(), location);
    }

    private static @Nullable Object resolveRawChest(@Nullable Handles h, @Nullable Location location) {
        if (h == null || location == null || location.getWorld() == null || !isPluginEnabled()) {
            return null;
        }
        try {
            return h.getChest.invoke(location);
        } catch (IllegalStateException notInitialized) {
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static @Nullable Object resolveValidBacking(Handles h, Object chest) {
        try {
            if ((boolean) h.isRemoved.invoke(chest)) {
                return null;
            }
            Object typeObj = h.getChestType.invoke(chest);
            String typeName = typeObj != null ? typeObj.toString() : "";
            if ("LINKED_CHEST".equals(typeName)
                && h.linkedChestClass != null
                && h.resolveBackingChest != null
                && h.linkedChestClass.isInstance(chest)) {
                Object backing = h.resolveBackingChest.invoke(chest);
                if (backing == null || backing == chest || (boolean) h.isRemoved.invoke(backing)) {
                    return null;
                }
                return backing;
            }
            return chest;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static @Nullable Handles resolveHandles() {
        if (!isPluginEnabled()) {
            return null;
        }
        Handles current = cachedHandles;
        if (current != null) {
            return current;
        }
        if (lookupFailed) {
            return null;
        }
        try {
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            Class<?> apiClass = Class.forName("com.aether.chests.api.AetherChestsAPI");
            MethodHandle getChest = lookup.unreflect(apiClass.getMethod("getChest", Location.class));
            MethodHandle getPriceProvider = lookup.unreflect(apiClass.getMethod("getPriceProvider"));

            Class<?> chestClass = Class.forName("com.aether.chests.api.chest.AetherChest");
            MethodHandle isRemoved = lookup.unreflect(chestClass.getMethod("isRemoved"));
            MethodHandle getChestType = lookup.unreflect(chestClass.getMethod("getChestType"));
            MethodHandle getPlacer = lookup.unreflect(chestClass.getMethod("getPlacer"));
            MethodHandle addItems = lookup.unreflect(chestClass.getMethod("addItems", ItemStack[].class));
            MethodHandle removeItem = lookup.unreflect(chestClass.getMethod("removeItem", int.class, ItemStack.class));
            MethodHandle getPages = lookup.unreflect(chestClass.getMethod("getPages"));
            MethodHandle markDirty = lookup.unreflect(chestClass.getMethod("markDirty"));

            Class<?> abstractChestClass = tryClass("com.aether.chests.chest.AbstractAetherChest");
            MethodHandle isOwnedBy = abstractChestClass != null
                ? lookup.unreflect(abstractChestClass.getMethod("isOwnedBy", UUID.class))
                : null;

            Class<?> storageChestClass = tryClass("com.aether.chests.api.chest.StorageChest");
            MethodHandle storageGetStoredItem = storageChestClass != null
                ? lookup.unreflect(storageChestClass.getMethod("getStoredItem")) : null;
            MethodHandle storageGetAmount = storageChestClass != null
                ? lookup.unreflect(storageChestClass.getMethod("getAmount")) : null;

            Class<?> linkedChestClass = tryClass("com.aether.chests.chest.LinkedAetherChest");
            MethodHandle resolveBacking = linkedChestClass != null
                ? lookup.unreflect(linkedChestClass.getMethod("resolveBackingChest")) : null;

            Class<?> priceProviderClass = tryClass("com.aether.chests.api.sell.PriceProvider");
            MethodHandle quoteSell = priceProviderClass != null
                ? lookup.unreflect(priceProviderClass.getMethod("quoteSell", OfflinePlayer.class, ItemStack.class)) : null;
            Class<?> saleQuoteClass = tryClass("com.aether.chests.api.sell.PriceProvider$SaleQuote");
            MethodHandle totalPrice = saleQuoteClass != null
                ? lookup.unreflect(saleQuoteClass.getMethod("totalPrice")) : null;
            MethodHandle consumed = saleQuoteClass != null
                ? lookup.unreflect(saleQuoteClass.getMethod("consumedAmount")) : null;

            Handles h = new Handles(
                getChest,
                getPriceProvider,
                isRemoved,
                getChestType,
                getPlacer,
                abstractChestClass,
                isOwnedBy,
                addItems,
                removeItem,
                getPages,
                markDirty,
                storageChestClass,
                storageGetStoredItem,
                storageGetAmount,
                linkedChestClass,
                resolveBacking,
                quoteSell,
                totalPrice,
                consumed
            );
            cachedHandles = h;
            return h;
        } catch (Throwable ignored) {
            lookupFailed = true;
            return null;
        }
    }

    private static @Nullable Class<?> tryClass(String name) {
        try {
            return Class.forName(name);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private record Handles(
        MethodHandle getChest,
        MethodHandle getPriceProvider,
        MethodHandle isRemoved,
        MethodHandle getChestType,
        MethodHandle getPlacer,
        @Nullable Class<?> abstractChestClass,
        @Nullable MethodHandle isOwnedBy,
        MethodHandle addItems,
        MethodHandle removeItem,
        MethodHandle getPages,
        MethodHandle markDirty,
        @Nullable Class<?> storageChestClass,
        @Nullable MethodHandle storageGetStoredItem,
        @Nullable MethodHandle storageGetAmount,
        @Nullable Class<?> linkedChestClass,
        @Nullable MethodHandle resolveBackingChest,
        @Nullable MethodHandle quoteSell,
        @Nullable MethodHandle saleQuoteTotalPrice,
        @Nullable MethodHandle saleQuoteConsumed
    ) {
    }
}
