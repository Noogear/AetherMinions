package com.aether.minions;

import com.aether.command.AetherCommands;
import com.aether.command.bridge.AetherCommandBridge;
import com.aether.command.spi.CommandMessages;
import com.aether.gui.menu.DeclarativeMenuHost;
import com.aether.hook.DeferredPluginHook;
import com.aether.item.CustomContentReloadBridge;
import com.aether.item.CustomItemRegistry;
import com.aether.kernel.AetherPlugin;
import com.aether.kernel.ModuleContext;
import com.aether.kernel.ModuleGraph;
import com.aether.minions.api.port.MinionService;
import com.aether.minions.command.MinionCommands;
import com.aether.minions.gui.SparrowMenuEngine;
import com.aether.minions.listener.BankSpaceListener;
import com.aether.minions.listener.WorldAndPlayerBridge;
import com.aether.minions.runtime.MinionRuntime;
import com.aether.minions.service.MinionServiceImpl;
import org.bukkit.Bukkit;
import org.bukkit.plugin.ServicePriority;
import org.jetbrains.annotations.Nullable;

import java.util.Map;

/**
 * AetherMinions Paper / Folia 26.3+ microkernel entrypoint.
 */
public final class AetherMinionsPlugin extends AetherPlugin {

    private @Nullable MinionRuntime runtime;
    private @Nullable MinionServiceImpl service;
    private @Nullable SparrowMenuEngine menuEngine;

    @Override
    protected void installModules(ModuleGraph graph) {
        graph.addModule("runtime", this::startRuntime);
        graph.addModule("services", this::registerServices, "runtime");
        graph.addModule("commands", this::startCommands, "services");
    }

    private void startRuntime(ModuleContext ctx) {
        DeclarativeMenuHost.setupSparrowUi(this);
        runtime = new MinionRuntime(this, ctx.reloader());
        ctx.onClose(() -> { runtime = null; menuEngine = null; service = null; });
        ctx.onClose(runtime::shutdown);
        service = new MinionServiceImpl(runtime);
        menuEngine = new SparrowMenuEngine(runtime, service);
        ctx.onClose(menuEngine::close);
        ctx.onClose(() -> DeferredPluginHook.detachAll(this));
        runtime.setToolWearListener(menuEngine::syncToolWear);
        runtime.setClickOpenHandler((player, minionId, sneak, action) -> {
            if (player.isOnline()) {
                menuEngine.handleMinionWorldClick(player, minionId, sneak, action);
            }
        });
        ctx.onReload(runtime::prepareReload);
        ctx.onReload(menuEngine::prepareReload);
        ctx.registerDiagnostics("runtime", runtime::diagnosticsSnapshot);
    }

    private void registerServices(ModuleContext ctx) {
        ctx.registerService(MinionService.class, service, ServicePriority.Normal);
        CustomItemRegistry.register(new MinionItemProvider(this, service));
        ctx.onClose(() -> CustomItemRegistry.unregister("aetherminions"));
        ctx.registerListener(new WorldAndPlayerBridge(runtime));
        if (Bukkit.getPluginManager().getPlugin("AetherSky") != null) {
            ctx.registerListener(new BankSpaceListener(runtime));
        }
    }

    private void startCommands(ModuleContext ctx) {
        AetherCommands commands = AetherCommands.builder(this)
            .messages(AetherCommandBridge.messages(runtime.config().messages(), Map.of(
                CommandMessages.KEY_NO_PERMISSION, "common.no-permission",
                CommandMessages.KEY_PLAYER_ONLY, "common.player-only"
            )))
            .build();
        new MinionCommands(this, runtime, service, menuEngine).registerInto(commands);
        commands.attachToLifecycle();
        runtime.start();
        ctx.onClose(CustomContentReloadBridge.attach(this, _ -> runtime.refreshCustomContent())::close);
    }
}
