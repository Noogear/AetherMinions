package com.aetherminions.integration;

import org.bukkit.Bukkit;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Method;

/**
 * Zero-hard-dependency reflection bridge for {@code RoseStacker}.
 * Lets Collector/Slayer handle stacked ground items and stacked entities gracefully
 * without requiring RoseStacker on the compile or runtime classpath.
 */
public final class RoseStackerBridge {

    private static volatile @Nullable Handles cachedHandles;
    private static volatile boolean lookupFailed;

    private RoseStackerBridge() {
    }

    public static boolean isAvailable() {
        return Bukkit.getServer() != null && Bukkit.getPluginManager().isPluginEnabled("RoseStacker");
    }

    public static void invalidateCache() {
        cachedHandles = null;
        lookupFailed = false;
    }

    public static int getItemAmount(@Nullable Item item) {
        if (item == null) {
            return 0;
        }
        Handles h = resolveHandles();
        if (h == null || h.getStackedItemMethod == null || h.itemGetStackSizeMethod == null) {
            return item.getItemStack().getAmount();
        }
        try {
            Object api = h.getInstanceMethod.invoke(null);
            Object stacked = h.getStackedItemMethod.invoke(api, item);
            if (stacked != null) {
                Object size = h.itemGetStackSizeMethod.invoke(stacked);
                if (size instanceof Integer count && count > 0) {
                    return count;
                }
            }
        } catch (Throwable ignored) {
        }
        return item.getItemStack().getAmount();
    }

    public static void setItemAmount(@Nullable Item item, int amount) {
        if (item == null) {
            return;
        }
        if (amount <= 0) {
            removeItem(item);
            return;
        }
        Handles h = resolveHandles();
        if (h != null && h.getStackedItemMethod != null && h.itemSetStackSizeMethod != null) {
            try {
                Object api = h.getInstanceMethod.invoke(null);
                Object stacked = h.getStackedItemMethod.invoke(api, item);
                if (stacked != null) {
                    h.itemSetStackSizeMethod.invoke(stacked, amount);
                    return;
                }
            } catch (Throwable ignored) {
            }
        }
        var stack = item.getItemStack().clone();
        stack.setAmount(Math.min(stack.getMaxStackSize(), amount));
        item.setItemStack(stack);
    }

    public static void removeItem(@Nullable Item item) {
        if (item == null) {
            return;
        }
        Handles h = resolveHandles();
        if (h != null && h.getStackedItemMethod != null && h.removeItemStackMethod != null) {
            try {
                Object api = h.getInstanceMethod.invoke(null);
                Object stacked = h.getStackedItemMethod.invoke(api, item);
                if (stacked != null) {
                    h.removeItemStackMethod.invoke(api, stacked);
                    return;
                }
            } catch (Throwable ignored) {
            }
        }
        item.remove();
    }

    public static int getEntityStackSize(@Nullable LivingEntity entity) {
        if (entity == null) {
            return 0;
        }
        Handles h = resolveHandles();
        if (h == null || h.getStackedEntityMethod == null || h.entityGetStackSizeMethod == null) {
            return 1;
        }
        try {
            Object api = h.getInstanceMethod.invoke(null);
            Object stacked = h.getStackedEntityMethod.invoke(api, entity);
            if (stacked != null) {
                Object size = h.entityGetStackSizeMethod.invoke(stacked);
                if (size instanceof Integer count && count > 0) {
                    return count;
                }
            }
        } catch (Throwable ignored) {
        }
        return 1;
    }

    private static @Nullable Handles resolveHandles() {
        if (!isAvailable()) {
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
            Class<?> apiClass = Class.forName("dev.rosewood.rosestacker.api.RoseStackerAPI");
            Method getInstanceMethod = apiClass.getMethod("getInstance");

            Method getStackedItemMethod = null;
            Method itemGetStackSizeMethod = null;
            Method itemSetStackSizeMethod = null;
            Method removeItemStackMethod = null;
            try {
                getStackedItemMethod = apiClass.getMethod("getStackedItem", Item.class);
                Class<?> stackedItemClass = Class.forName("dev.rosewood.rosestacker.stack.StackedItem");
                itemGetStackSizeMethod = stackedItemClass.getMethod("getStackSize");
                itemSetStackSizeMethod = stackedItemClass.getMethod("setStackSize", int.class);
                removeItemStackMethod = apiClass.getMethod("removeItemStack", stackedItemClass);
            } catch (Throwable ignored) {
            }

            Method getStackedEntityMethod = null;
            Method entityGetStackSizeMethod = null;
            try {
                getStackedEntityMethod = apiClass.getMethod("getStackedEntity", LivingEntity.class);
                Class<?> stackedEntityClass = Class.forName("dev.rosewood.rosestacker.stack.StackedEntity");
                entityGetStackSizeMethod = stackedEntityClass.getMethod("getStackSize");
            } catch (Throwable ignored) {
            }

            Handles resolved = new Handles(
                getInstanceMethod,
                getStackedItemMethod,
                itemGetStackSizeMethod,
                itemSetStackSizeMethod,
                removeItemStackMethod,
                getStackedEntityMethod,
                entityGetStackSizeMethod
            );
            cachedHandles = resolved;
            return resolved;
        } catch (Throwable ignored) {
            lookupFailed = true;
            return null;
        }
    }

    private record Handles(
        Method getInstanceMethod,
        @Nullable Method getStackedItemMethod,
        @Nullable Method itemGetStackSizeMethod,
        @Nullable Method itemSetStackSizeMethod,
        @Nullable Method removeItemStackMethod,
        @Nullable Method getStackedEntityMethod,
        @Nullable Method entityGetStackSizeMethod
    ) {
    }
}
