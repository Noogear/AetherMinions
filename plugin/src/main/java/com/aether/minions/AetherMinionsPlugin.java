package com.aether.minions;

import com.aether.command.AetherCommands;
import com.aether.command.bridge.AetherCommandBridge;
import com.aether.command.spi.CommandMessages;
import com.aether.hook.DeferredPluginHook;
import com.aether.minions.api.AetherMinionsAPI;
import com.aether.minions.api.port.MinionService;
import com.aether.minions.command.MinionCommands;
import com.aether.minions.gui.SparrowMenuEngine;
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

        AetherCommands commands = AetherCommands.builder(this)
            .messages(AetherCommandBridge.messages(runtime.config().messages(), java.util.Map.of(
                CommandMessages.KEY_NO_PERMISSION, "common.no-permission",
                CommandMessages.KEY_PLAYER_ONLY, "common.player-only"
            )))
            .build();
        new MinionCommands(this, runtime, service, menuEngine).registerInto(commands);
        commands.attachToLifecycle();
        runtime.start();
    }

    @Override
    public void onDisable() {
        DeferredPluginHook.detachAll(this);
        AetherMinionsAPI.setService(null);
        Bukkit.getServicesManager().unregisterAll(this);
        if (runtime != null) {
            runtime.shutdown();
            runtime = null;
        }
    }
}
