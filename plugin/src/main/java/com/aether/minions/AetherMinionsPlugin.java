package com.aether.minions;

import com.aether.command.AetherCommands;
import com.aether.command.bridge.AetherCommandBridge;
import com.aether.command.spi.CommandMessages;
import com.aether.economy.TreasurySpaceNotifier;
import com.aether.gui.menu.DeclarativeMenuHost;
import com.aether.item.CustomContentReloadBridge;
import com.aether.item.CustomItemRegistry;
import com.aether.kernel.AetherPlugin;
import com.aether.kernel.ComponentContext;
import com.aether.kernel.ComponentLifecycle;
import com.aether.minions.api.port.MinionService;
import com.aether.minions.command.MinionCommands;
import com.aether.minions.gui.SparrowMenuEngine;
import com.aether.minions.listener.WorldAndPlayerBridge;
import com.aether.minions.runtime.MinionRuntime;
import com.aether.minions.service.MinionServiceImpl;
import org.bukkit.plugin.ServicePriority;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;

/**
 * AetherMinions Paper / Folia 26.3+ component-driven plugin entrypoint.
 */
public final class AetherMinionsPlugin extends AetherPlugin {

    private @Nullable MinionRuntime runtime;
    private @Nullable MinionServiceImpl service;
    private @Nullable SparrowMenuEngine menuEngine;

    @Override
    protected List<Object> components() {
        return List.of(
                new RuntimeComponent(),
                new ServicesComponent(),
                new CommandsComponent()
        );
    }

    private final class RuntimeComponent implements ComponentLifecycle.Loadable {
        @Override
        public void load(ComponentContext ctx) {
            DeclarativeMenuHost.setupSparrowUi(AetherMinionsPlugin.this);
            runtime = new MinionRuntime(AetherMinionsPlugin.this, ctx.reloader());
            ctx.onClose(() -> { runtime = null; menuEngine = null; service = null; });
            ctx.onClose(runtime::shutdown);
            service = new MinionServiceImpl(runtime);
            menuEngine = new SparrowMenuEngine(runtime, service);
            ctx.onClose(menuEngine::close);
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
    }

    private final class ServicesComponent implements ComponentLifecycle.Enableable {
        @Override
        public void enable(ComponentContext ctx) {
            ctx.register(MinionService.class, service, ServicePriority.Normal);
            ctx.exportToBukkit(MinionService.class, service, ServicePriority.Normal);
            CustomItemRegistry.register(new MinionItemProvider(AetherMinionsPlugin.this, service));
            ctx.onClose(() -> CustomItemRegistry.unregister("aetherminions"));
            ctx.registerListener(new WorldAndPlayerBridge(runtime));
            TreasurySpaceNotifier.onSpaceFreed(AetherMinionsPlugin.this, runtime::bankSpaceFreed);
        }
    }

    private final class CommandsComponent implements ComponentLifecycle.PostEnableable {
        @Override
        public void postEnable(ComponentContext ctx) {
            AetherCommands commands = AetherCommands.builder(AetherMinionsPlugin.this)
                    .messages(AetherCommandBridge.messages(runtime.config().messages(), Map.of(
                            CommandMessages.KEY_NO_PERMISSION, "common.no-permission",
                            CommandMessages.KEY_PLAYER_ONLY, "common.player-only"
                    )))
                    .build();
            new MinionCommands(AetherMinionsPlugin.this, runtime, service, menuEngine).registerInto(commands);
            commands.attachToLifecycle();
            runtime.start();
            ctx.onClose(CustomContentReloadBridge.attach(AetherMinionsPlugin.this, _ -> runtime.refreshCustomContent())::close);
        }
    }
}
