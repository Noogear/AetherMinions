package com.aetherminions.integration;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Logger;

/**
 * Zero-hard-dependency MethodHandle bridge to LuckPerms {@code CachedPermissionData} with
 * live {@code UserDataRecalculateEvent} cache invalidation.
 */
public final class LuckPermsBridge {

    private final boolean available;
    private final @Nullable Object api;
    private final @Nullable MethodHandle getUserManagerHandle;
    private final @Nullable MethodHandle getUserHandle;
    private final @Nullable MethodHandle getCachedDataHandle;
    private final @Nullable MethodHandle getPermissionDataHandle;
    private final @Nullable MethodHandle checkPermissionHandle;
    private final @Nullable MethodHandle tristateAsBooleanHandle;
    private final @Nullable MethodHandle closeSubHandle;
    private final @Nullable Object subscription;

    public LuckPermsBridge(@Nullable Plugin plugin, @Nullable Logger logger, @Nullable Consumer<UUID> onRecalc) {
        Object resolvedApi = null;
        MethodHandle userMgrH = null;
        MethodHandle getUserH = null;
        MethodHandle getCachedH = null;
        MethodHandle getPermDataH = null;
        MethodHandle checkPermH = null;
        MethodHandle asBoolH = null;
        MethodHandle closeSubH = null;
        Object subObj = null;
        boolean ok = false;

        if (Bukkit.getServer() != null && Bukkit.getPluginManager().isPluginEnabled("LuckPerms")) {
            try {
                Class<?> providerClass = Class.forName("net.luckperms.api.LuckPermsProvider");
                Class<?> lpClass = Class.forName("net.luckperms.api.LuckPerms");
                Class<?> userMgrClass = Class.forName("net.luckperms.api.model.user.UserManager");
                Class<?> userClass = Class.forName("net.luckperms.api.model.user.User");
                Class<?> cachedDataClass = Class.forName("net.luckperms.api.cacheddata.CachedDataManager");
                Class<?> permDataClass = Class.forName("net.luckperms.api.cacheddata.CachedPermissionData");
                Class<?> tristateClass = Class.forName("net.luckperms.api.util.Tristate");

                MethodHandles.Lookup lookup = MethodHandles.publicLookup();
                resolvedApi = lookup.findStatic(providerClass, "get", MethodType.methodType(lpClass)).invoke();
                if (resolvedApi != null) {
                    userMgrH = lookup.findVirtual(lpClass, "getUserManager", MethodType.methodType(userMgrClass));
                    getUserH = lookup.findVirtual(userMgrClass, "getUser", MethodType.methodType(userClass, UUID.class));
                    getCachedH = lookup.findVirtual(userClass, "getCachedData", MethodType.methodType(cachedDataClass));
                    getPermDataH = lookup.findVirtual(cachedDataClass, "getPermissionData", MethodType.methodType(permDataClass));
                    checkPermH = lookup.findVirtual(permDataClass, "checkPermission", MethodType.methodType(tristateClass, String.class));
                    asBoolH = lookup.findVirtual(tristateClass, "asBoolean", MethodType.methodType(boolean.class));
                    ok = true;

                    if (plugin != null && onRecalc != null) {
                        Class<?> busClass = Class.forName("net.luckperms.api.event.EventBus");
                        Class<?> evtClass = Class.forName("net.luckperms.api.event.user.UserDataRecalculateEvent");
                        Class<?> subClass = Class.forName("net.luckperms.api.event.EventSubscription");
                        Object bus = lookup.findVirtual(lpClass, "getEventBus", MethodType.methodType(busClass)).invoke(resolvedApi);
                        MethodHandle evtUser = lookup.findVirtual(evtClass, "getUser", MethodType.methodType(userClass));
                        MethodHandle userUuid = lookup.findVirtual(userClass, "getUniqueId", MethodType.methodType(UUID.class));
                        MethodHandle subMethod = lookup.findVirtual(busClass, "subscribe", MethodType.methodType(subClass, Object.class, Class.class, Consumer.class));
                        @SuppressWarnings("rawtypes")
                        Consumer listener = evt -> {
                            try {
                                Object u = evtUser.invoke(evt);
                                if (u != null) {
                                    UUID id = (UUID) userUuid.invoke(u);
                                    if (id != null) onRecalc.accept(id);
                                }
                            } catch (Throwable ignored) {
                            }
                        };
                        subObj = subMethod.invoke(bus, plugin, evtClass, listener);
                        closeSubH = lookup.findVirtual(subClass, "close", MethodType.methodType(void.class));
                    }
                    if (logger != null) {
                        logger.info("已检测到 LuckPerms，启用缓存权限与限额判定。");
                    }
                }
            } catch (Throwable ignored) {
                ok = false;
            }
        }

        this.available = ok;
        this.api = ok ? resolvedApi : null;
        this.getUserManagerHandle = userMgrH;
        this.getUserHandle = getUserH;
        this.getCachedDataHandle = getCachedH;
        this.getPermissionDataHandle = getPermDataH;
        this.checkPermissionHandle = checkPermH;
        this.tristateAsBooleanHandle = asBoolH;
        this.closeSubHandle = closeSubH;
        this.subscription = subObj;
    }

    public boolean isAvailable() {
        return available;
    }

    public Optional<Boolean> checkPermission(UUID uuid, String node) {
        if (!available || api == null) {
            return Optional.empty();
        }
        try {
            Object mgr = getUserManagerHandle.invoke(api);
            Object user = getUserHandle.invoke(mgr, uuid);
            if (user == null) {
                return Optional.empty();
            }
            Object cached = getCachedDataHandle.invoke(user);
            Object permData = getPermissionDataHandle.invoke(cached);
            Object tristate = checkPermissionHandle.invoke(permData, node);
            return Optional.of((boolean) tristateAsBooleanHandle.invoke(tristate));
        } catch (Throwable ignored) {
            return Optional.empty();
        }
    }

    public boolean hasPermission(Player player, String permission) {
        if (permission == null || permission.isBlank()) {
            return true;
        }
        Optional<Boolean> lp = checkPermission(player.getUniqueId(), permission);
        return lp.orElseGet(() -> player.hasPermission(permission));
    }

    public void close() {
        if (subscription != null && closeSubHandle != null) {
            try {
                closeSubHandle.invoke(subscription);
            } catch (Throwable ignored) {
            }
        }
    }
}
