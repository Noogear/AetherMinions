package com.aether.minions;

import com.aether.runtime.hub.AetherServiceHub;

import com.aether.item.CustomContentReloadBridge;
import com.aether.item.CustomItemProvider;
import com.aether.item.CustomItemRegistry;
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
import com.aether.gui.menu.DeclarativeMenuHost;
import org.bukkit.Bukkit;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.List;

/**
 * AetherMinions Paper / Folia 26.3+ entrypoint.
 */
public final class AetherMinionsPlugin extends JavaPlugin {

    private @Nullable MinionRuntime runtime;
    private @Nullable SparrowMenuEngine menuEngine;
    private CustomContentReloadBridge.Handle customContent;

    @Override
    public void onEnable() {
        if (!AetherServiceHub.validateEnvironment(this)) {
            return;
        }
        DeclarativeMenuHost.setupSparrowUi(this);

        this.runtime = new MinionRuntime(this);
        MinionServiceImpl service = new MinionServiceImpl(runtime);
        this.menuEngine = new SparrowMenuEngine(runtime, service);
        SparrowMenuEngine menuEngine = this.menuEngine;

        runtime.setToolWearListener(menuEngine::syncToolWear);
        runtime.setClickOpenHandler((player, minionId, sneak, action) -> {
            if (!player.isOnline()) {
                return;
            }
            menuEngine.handleMinionWorldClick(player, minionId, sneak, action);
        });

        AetherMinionsAPI.setService(service);
        Bukkit.getServicesManager().register(MinionService.class, service, this, ServicePriority.Normal);
        registerCustomItemProvider(service);
        Bukkit.getPluginManager().registerEvents(new WorldAndPlayerBridge(runtime), this);
        if (Bukkit.getPluginManager().getPlugin("AetherSky") != null) {
            Bukkit.getPluginManager().registerEvents(new com.aether.minions.listener.BankSpaceListener(runtime), this);
        }

        AetherCommands commands = AetherCommands.builder(this)
            .messages(AetherCommandBridge.messages(runtime.config().messages(), java.util.Map.of(
                CommandMessages.KEY_NO_PERMISSION, "common.no-permission",
                CommandMessages.KEY_PLAYER_ONLY, "common.player-only"
            )))
            .build();
        new MinionCommands(this, runtime, service, menuEngine).registerInto(commands);
        commands.attachToLifecycle();
        runtime.start();
        customContent = CustomContentReloadBridge.attach(this, provider -> runtime.refreshCustomContent());
    }

    private void registerCustomItemProvider(MinionServiceImpl service) {
        CustomItemRegistry.register(new CustomItemProvider() {
            @Override
            public String namespace() {
                return "aetherminions";
            }

            @Override
            public Collection<String> aliases() {
                return List.of("aetherminion");
            }

            @Override
            public boolean isAvailable() {
                return isEnabled() && runtime != null;
            }

            @Override
            public @Nullable ItemStack buildItem(String spec) {
                if (spec == null || spec.isBlank()) {
                    return null;
                }
                String[] parts = spec.trim().split(":");
                String jobId = parts[0].trim();
                if (jobId.isEmpty()) {
                    return null;
                }
                int level = 1;
                if (parts.length >= 2) {
                    try {
                        level = Math.max(1, Integer.parseInt(parts[1].trim()));
                    } catch (NumberFormatException ex) {
                        return null;
                    }
                }
                ItemStack built = service.createMinionItem(jobId, level, -1);
                return (built != null && !built.getType().isAir()) ? built : null;
            }

            @Override
            public @Nullable String identifyItem(ItemStack stack) {
                MinionServiceImpl.PlaceItemPayload payload = MinionServiceImpl.parseMinionItem(stack);
                return payload != null ? payload.jobId() + ":" + payload.level() : null;
            }
        });
    }

    @Override
    public void onDisable() {
        CustomItemRegistry.unregister("aetherminions");
        if (customContent != null) {
            customContent.close();
            customContent = null;
        }
        DeferredPluginHook.detachAll(this);
        AetherMinionsAPI.setService(null);
        Bukkit.getServicesManager().unregisterAll(this);
        if (menuEngine != null) {
            menuEngine.close();
            menuEngine = null;
        }
        if (runtime != null) {
            runtime.shutdown();
            runtime = null;
        }
        AetherServiceHub.closePluginScope(this);
    }
}
