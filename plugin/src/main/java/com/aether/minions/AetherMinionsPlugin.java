package com.aether.minions;

import com.aether.item.CustomContentReloadBridge;
import com.aether.item.CustomItemRegistry;
import com.aether.command.AetherCommands;
import com.aether.command.bridge.AetherCommandBridge;
import com.aether.command.spi.CommandMessages;
import com.aether.hook.DeferredPluginHook;
import com.aether.minions.api.port.MinionService;
import com.aether.minions.command.MinionCommands;
import com.aether.minions.gui.SparrowMenuEngine;
import com.aether.minions.listener.WorldAndPlayerBridge;
import com.aether.minions.runtime.MinionRuntime;
import com.aether.minions.service.MinionServiceImpl;
import com.aether.gui.menu.DeclarativeMenuHost;
import org.bukkit.Bukkit;
import org.bukkit.plugin.ServicePriority;
import com.aether.kernel.AetherPlugin;
import com.aether.kernel.ModuleGraph;
import com.aether.extension.ResourceScope;
import org.jetbrains.annotations.Nullable;


/**
 * AetherMinions Paper / Folia 26.3+ entrypoint.
 */
public final class AetherMinionsPlugin extends AetherPlugin {

    private @Nullable MinionRuntime runtime;
    private @Nullable SparrowMenuEngine menuEngine;

    @Override
    protected void installModules(ModuleGraph graph) {
        graph.add("runtime", this::startRuntime);
        graph.add("services", this::registerServices, "runtime");
        graph.add("commands", this::startCommands, "services");
    }

    private MinionServiceImpl service;

    private void startRuntime(ResourceScope scope) {
        DeclarativeMenuHost.setupSparrowUi(this);
        runtime = new MinionRuntime(this);
        scope.onClose(() -> { runtime = null; menuEngine = null; service = null; });
        scope.onClose(runtime::shutdown);
        service = new MinionServiceImpl(runtime);
        menuEngine = new SparrowMenuEngine(runtime, service);
        scope.onClose(menuEngine::close);
        scope.onClose(() -> DeferredPluginHook.detachAll(this));
        runtime.setToolWearListener(menuEngine::syncToolWear);
        runtime.setClickOpenHandler((player, minionId, sneak, action) -> {
            if (!player.isOnline()) {
                return;
            }
            menuEngine.handleMinionWorldClick(player, minionId, sneak, action);
        });

    }

    private void registerServices(ResourceScope scope) {
        scope.onClose(() -> Bukkit.getServicesManager().unregisterAll(this));
        Bukkit.getServicesManager().register(MinionService.class, service, this, ServicePriority.Normal);
        CustomItemRegistry.register(new MinionItemProvider(this, service));
        scope.onClose(() -> CustomItemRegistry.unregister("aetherminions"));
        scope.registerListener(this, new WorldAndPlayerBridge(runtime));
        if (Bukkit.getPluginManager().getPlugin("AetherSky") != null) {
            scope.registerListener(this, new com.aether.minions.listener.BankSpaceListener(runtime));
        }
    }

    private void startCommands(ResourceScope scope) {
        AetherCommands commands = AetherCommands.builder(this)
            .messages(AetherCommandBridge.messages(runtime.config().messages(), java.util.Map.of(
                CommandMessages.KEY_NO_PERMISSION, "common.no-permission",
                CommandMessages.KEY_PLAYER_ONLY, "common.player-only"
            )))
            .build();
        new MinionCommands(this, runtime, service, menuEngine).registerInto(commands);
        commands.attachToLifecycle();
        runtime.start();
        scope.onClose(CustomContentReloadBridge.attach(this, provider -> runtime.refreshCustomContent())::close);
    }
}
