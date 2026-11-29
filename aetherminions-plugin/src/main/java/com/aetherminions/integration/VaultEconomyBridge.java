package com.aetherminions.integration;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.jetbrains.annotations.Nullable;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.logging.Logger;

/**
 * Zero-hard-dependency MethodHandle bridge to Vault (or VaultUnlocked) {@code Economy} service.
 */
public final class VaultEconomyBridge {

    private volatile boolean available;
    private @Nullable Object economyService;
    private @Nullable MethodHandle getBalanceHandle;
    private @Nullable MethodHandle hasHandle;
    private @Nullable MethodHandle withdrawPlayerHandle;
    private @Nullable MethodHandle depositPlayerHandle;
    private @Nullable MethodHandle formatHandle;

    @SuppressWarnings({"rawtypes", "unchecked"})
    public boolean init(@Nullable Logger logger) {
        if (Bukkit.getServer() == null) {
            return false;
        }
        try {
            Class<?> economyClass = Class.forName("net.milkbowl.vault.economy.Economy");
            RegisteredServiceProvider<?> rsp = Bukkit.getServicesManager().getRegistration((Class) economyClass);
            if (rsp == null || rsp.getProvider() == null) {
                this.available = false;
                return false;
            }
            Object econ = rsp.getProvider();
            Class<?> responseClass = Class.forName("net.milkbowl.vault.economy.EconomyResponse");
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();

            this.getBalanceHandle = lookup.findVirtual(economyClass, "getBalance", MethodType.methodType(double.class, OfflinePlayer.class));
            this.hasHandle = lookup.findVirtual(economyClass, "has", MethodType.methodType(boolean.class, OfflinePlayer.class, double.class));
            this.withdrawPlayerHandle = lookup.findVirtual(economyClass, "withdrawPlayer", MethodType.methodType(responseClass, OfflinePlayer.class, double.class));
            this.depositPlayerHandle = lookup.findVirtual(economyClass, "depositPlayer", MethodType.methodType(responseClass, OfflinePlayer.class, double.class));
            this.formatHandle = lookup.findVirtual(economyClass, "format", MethodType.methodType(String.class, double.class));

            this.economyService = econ;
            this.available = true;
            if (logger != null) {
                logger.info("已连接 Vault 经济系统，商店/升级/金钱喂食/自动售卖已激活。");
            }
            return true;
        } catch (Throwable ignored) {
            this.available = false;
            return false;
        }
    }

    public boolean isAvailable() {
        return available && economyService != null;
    }

    public double balance(OfflinePlayer player) {
        if (!isAvailable() || getBalanceHandle == null) {
            return 0.0;
        }
        try {
            return (double) getBalanceHandle.invoke(economyService, player);
        } catch (Throwable ignored) {
            return 0.0;
        }
    }

    public boolean has(OfflinePlayer player, double amount) {
        if (amount <= 0.0) {
            return true;
        }
        if (!isAvailable() || hasHandle == null) {
            return false;
        }
        try {
            return (boolean) hasHandle.invoke(economyService, player, amount);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public boolean withdraw(OfflinePlayer player, double amount) {
        if (amount <= 0.0) {
            return true;
        }
        if (!isAvailable() || withdrawPlayerHandle == null) {
            return false;
        }
        try {
            if (!has(player, amount)) {
                return false;
            }
            withdrawPlayerHandle.invoke(economyService, player, amount);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public boolean deposit(OfflinePlayer player, double amount) {
        if (amount <= 0.0) {
            return true;
        }
        if (!isAvailable() || depositPlayerHandle == null) {
            return false;
        }
        try {
            depositPlayerHandle.invoke(economyService, player, amount);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public String format(double amount) {
        if (isAvailable() && formatHandle != null) {
            try {
                return (String) formatHandle.invoke(economyService, amount);
            } catch (Throwable ignored) {
            }
        }
        return String.format("%.2f", amount);
    }
}
