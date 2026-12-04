package com.aether.minions;

import com.aether.command.AetherCommandRegistrar;
import com.aether.hook.DeferredPluginHook;
import com.aether.minions.api.AetherMinionsAPI;
import com.aether.minions.api.port.MinionService;
import com.aether.minions.command.MinionCommands;
import com.aether.minions.gui.SparrowMenuEngine;
import com.aether.minions.hook.PlaceholderApiHook;
import com.aether.minions.listener.WorldAndPlayerBridge;
import com.aether.minions.runtime.MinionRuntime;
import com.aether.minions.service.MinionServiceImpl;
import net.momirealms.sparrow.ui.SparrowUI;
import org.bukkit.Bukkit;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.Nullable;

/**
 * AetherMinions Paper / Folia 1.21.4+ ~ 26.3 entrypoint.
 */
public final class AetherMinionsPlugin extends JavaPlugin {

    private @Nullable MinionRuntime runtime;
    private volatile @Nullable Runnable papiUnregister;

    @Override
    public void onEnable() {
        SparrowUI.getInstance().setUp(this);

        this.runtime = new MinionRuntime(this);
        MinionServiceImpl service = new MinionServiceImpl(runtime);
        SparrowMenuEngine menuEngine = new SparrowMenuEngine(runtime, service);

        runtime.setClickOpenHandler((player, minionId, sneak, action) -> {
            if (!player.isOnline()) {
                return;
            }
            menuEngine.handleMinionWorldClick(player, minionId, sneak, action);
        });

        AetherMinionsAPI.setService(service);
        Bukkit.getServicesManager().register(MinionService.class, service, this, ServicePriority.Normal);
        Bukkit.getPluginManager().registerEvents(new WorldAndPlayerBridge(runtime), this);

        AetherCommandRegistrar commandRegistrar = new AetherCommandRegistrar();
        new MinionCommands(this, runtime, service, menuEngine).register(commandRegistrar);
        commandRegistrar.attachToLifecycle(this);
        runtime.start();

        if (runtime.config().main().hooks().placeholderApiEnabled()) {
            DeferredPluginHook.whenEnabled(this, "PlaceholderAPI", () -> {
                if (runtime != null) {
                    this.papiUnregister = PapiBootstrap.register(runtime);
                }
            });
        }
    }

    @Override
    public void onDisable() {
        DeferredPluginHook.detachAll(this);
        if (papiUnregister != null) {
            try {
                papiUnregister.run();
            } catch (Throwable ignored) {
            }
            papiUnregister = null;
        }
        AetherMinionsAPI.setService(null);
        Bukkit.getServicesManager().unregisterAll(this);
        if (runtime != null) {
            runtime.shutdown();
            runtime = null;
        }
    }

    /** Isolates optional PlaceholderAPI bytecode references from the plugin entrypoint class. */
    private static final class PapiBootstrap {
        static Runnable register(MinionRuntime runtime) {
            PlaceholderApiHook hook = new PlaceholderApiHook(runtime);
            hook.register();
            return hook::unregister;
        }
    }
}
