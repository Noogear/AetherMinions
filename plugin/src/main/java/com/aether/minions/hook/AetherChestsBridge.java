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

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Zero-hard-dependency reflection bridge for {@code AetherChestsAPI} supporting
 * {@code RegularChest}, {@code StorageChest} ({@link BigInteger}-backed units),
 * {@code LinkedChest} proxies, and shared {@code PriceProvider} quotes without touching
 * decorative GUI slots or triggering chest GUI listeners.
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
        Handles h = resolveHandles();
        Object chest = resolveRawChest(h, location);
        if (h == null || chest == null) {
            return true;
        }
        if (accessor instanceof Player online && online.hasPermission(BYPASS_OWNER_PERMISSION)) {
            return true;
        }
        Object target = resolveValidBacking(h, chest);
        if (target == null) {
            target = chest;
        }
        try {
            if (h.isOwnedByMethod != null) {
                Object own = h.isOwnedByMethod.invoke(target, accessor.getUniqueId());
                if (own instanceof Boolean b) {
                    return b;
                }
            }
            Object placer = h.getPlacerMethod.invoke(target);
            if (placer instanceof UUID placerId) {
                return placerId.equals(accessor.getUniqueId());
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
            // Chest or its linked host was removed/invalidated; signal handled=false so caller sees unplaced drops.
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
            Map<Integer, ItemStack> overflowMap = (Map<Integer, ItemStack>) h.addItemsMethod.invoke(backing, (Object) payload);
            h.markDirtyMethod.invoke(backing);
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
            // Handle StorageChest first so decorative display GUI slots are never read or sold.
            if (h.storageChestClass != null && h.storageChestClass.isInstance(backing)) {
                ItemStack stored = (ItemStack) h.storageGetStoredItemMethod.invoke(backing);
                BigInteger amount = (BigInteger) h.storageGetAmountMethod.invoke(backing);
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
                h.removeItemMethod.invoke(backing, batch, quoteProbe);
                h.markDirtyMethod.invoke(backing);
                return new SellOutcome(true, batch, unitPrice * batch);
            }

            Inventory[] pages = (Inventory[]) h.getPagesMethod.invoke(backing);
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
                h.markDirtyMethod.invoke(backing);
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
        if (h == null || h.getPriceProviderMethod == null || h.quoteSellMethod == null) {
            return 0.0;
        }
        try {
            Object provider = h.getPriceProviderMethod.invoke(null);
            if (provider == null) {
                return 0.0;
            }
            ItemStack single = item.clone();
            single.setAmount(1);
            @SuppressWarnings("unchecked")
            Optional<?> quoteOpt = (Optional<?>) h.quoteSellMethod.invoke(provider, seller, single);
            if (quoteOpt == null || quoteOpt.isEmpty()) {
                return 0.0;
            }
            Object quote = quoteOpt.get();
            BigDecimal total = (BigDecimal) h.saleQuoteTotalPriceMethod.invoke(quote);
            int consumed = (Integer) h.saleQuoteConsumedMethod.invoke(quote);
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
            return h.getChestMethod.invoke(null, location);
        } catch (IllegalStateException notInitialized) {
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static @Nullable Object resolveValidBacking(Handles h, Object chest) {
        try {
            if (Boolean.TRUE.equals(h.isRemovedMethod.invoke(chest))) {
                return null;
            }
            Object typeObj = h.getChestTypeMethod.invoke(chest);
            String typeName = typeObj != null ? typeObj.toString() : "";
            if ("LINKED_CHEST".equals(typeName) && h.resolveBackingChestMethod != null && h.resolveBackingChestMethod.isInstanceOf(chest)) {
                Object backing = h.resolveBackingChestMethod.invoke(chest);
                if (backing == null || backing == chest || Boolean.TRUE.equals(h.isRemovedMethod.invoke(backing))) {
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
            Class<?> apiClass = Class.forName("com.aether.chests.api.AetherChestsAPI");
            Method getChestMethod = apiClass.getMethod("getChest", Location.class);
            Method getPriceProviderMethod = apiClass.getMethod("getPriceProvider");

            Class<?> chestClass = Class.forName("com.aether.chests.api.chest.AetherChest");
            Method isRemovedMethod = chestClass.getMethod("isRemoved");
            Method getChestTypeMethod = chestClass.getMethod("getChestType");
            Method getPlacerMethod = chestClass.getMethod("getPlacer");
            Method addItemsMethod = chestClass.getMethod("addItems", ItemStack[].class);
            Method removeItemMethod = chestClass.getMethod("removeItem", int.class, ItemStack.class);
            Method getPagesMethod = chestClass.getMethod("getPages");
            Method markDirtyMethod = chestClass.getMethod("markDirty");

            Class<?> abstractChestClass = tryClass("com.aether.chests.chest.AbstractAetherChest");
            Method isOwnedByMethod = abstractChestClass != null
                ? abstractChestClass.getMethod("isOwnedBy", UUID.class)
                : null;

            Class<?> storageChestClass = tryClass("com.aether.chests.api.chest.StorageChest");
            Method storageGetStoredItemMethod = storageChestClass != null
                ? storageChestClass.getMethod("getStoredItem") : null;
            Method storageGetAmountMethod = storageChestClass != null
                ? storageChestClass.getMethod("getAmount") : null;

            Class<?> linkedChestClass = tryClass("com.aether.chests.chest.LinkedAetherChest");
            Method resolveBackingRaw = linkedChestClass != null
                ? linkedChestClass.getMethod("resolveBackingChest") : null;
            TypedMethod resolveBacking = (linkedChestClass != null && resolveBackingRaw != null)
                ? new TypedMethod(linkedChestClass, resolveBackingRaw) : null;

            Class<?> priceProviderClass = tryClass("com.aether.chests.api.sell.PriceProvider");
            Method quoteSellMethod = priceProviderClass != null
                ? priceProviderClass.getMethod("quoteSell", OfflinePlayer.class, ItemStack.class) : null;
            Class<?> saleQuoteClass = tryClass("com.aether.chests.api.sell.PriceProvider$SaleQuote");
            Method totalPriceMethod = saleQuoteClass != null ? saleQuoteClass.getMethod("totalPrice") : null;
            Method consumedMethod = saleQuoteClass != null ? saleQuoteClass.getMethod("consumedAmount") : null;

            Handles h = new Handles(
                getChestMethod,
                getPriceProviderMethod,
                isRemovedMethod,
                getChestTypeMethod,
                getPlacerMethod,
                isOwnedByMethod,
                addItemsMethod,
                removeItemMethod,
                getPagesMethod,
                markDirtyMethod,
                storageChestClass,
                storageGetStoredItemMethod,
                storageGetAmountMethod,
                resolveBacking,
                quoteSellMethod,
                totalPriceMethod,
                consumedMethod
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

    private record TypedMethod(Class<?> owner, Method method) {
        boolean isInstanceOf(Object target) {
            return owner.isInstance(target);
        }

        Object invoke(Object target) throws Exception {
            return method.invoke(target);
        }
    }

    private record Handles(
        Method getChestMethod,
        Method getPriceProviderMethod,
        Method isRemovedMethod,
        Method getChestTypeMethod,
        Method getPlacerMethod,
        @Nullable Method isOwnedByMethod,
        Method addItemsMethod,
        Method removeItemMethod,
        Method getPagesMethod,
        Method markDirtyMethod,
        @Nullable Class<?> storageChestClass,
        @Nullable Method storageGetStoredItemMethod,
        @Nullable Method storageGetAmountMethod,
        @Nullable TypedMethod resolveBackingChestMethod,
        @Nullable Method quoteSellMethod,
        @Nullable Method saleQuoteTotalPriceMethod,
        @Nullable Method saleQuoteConsumedMethod
    ) {
    }
}
