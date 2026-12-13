package com.aether.minions.command;

import com.aether.command.AetherCommands;
import com.aether.command.CommandContext;
import com.aether.command.Reply;
import com.aether.command.annotation.Arg;
import com.aether.command.annotation.Command;
import com.aether.command.annotation.Perm;
import com.aether.command.annotation.Sub;
import com.aether.command.argument.ArgumentTypeAdapter;
import com.aether.item.InventoryDrops;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.config.JobSpec;
import com.aether.minions.gui.SparrowMenuEngine;
import com.aether.minions.job.UpgradeModuleService;
import com.aether.minions.runtime.MinionRuntime;
import com.aether.minions.service.MinionServiceImpl;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Declarative {@code aether-command} v2 trees for {@code /minion} and {@code /aetherminions},
 * with strongly-typed {@link JobSpec} Tooltip tab-completion, auto-aggregated root permissions,
 * optional-argument expansion, and interactive {@code help}.
 */
public final class MinionCommands {

    private final Plugin plugin;
    private final MinionRuntime runtime;
    private final MinionServiceImpl service;
    private final SparrowMenuEngine menuEngine;

    public MinionCommands(
        Plugin plugin,
        MinionRuntime runtime,
        MinionServiceImpl service,
        SparrowMenuEngine menuEngine
    ) {
        this.plugin = plugin;
        this.runtime = runtime;
        this.service = service;
        this.menuEngine = menuEngine;
    }

    public void registerInto(AetherCommands commands) {
        var cmdCfg = runtime.config().main().commands();
        commands.property("cmd.player", cmdCfg.playerCommand())
            .listProperty("cmd.playerAliases", cmdCfg.playerAliases())
            .property("cmd.playerDesc", cmdCfg.playerDescription())
            .property("cmd.admin", cmdCfg.adminCommand())
            .listProperty("cmd.adminAliases", cmdCfg.adminAliases())
            .property("cmd.adminDesc", cmdCfg.adminDescription());

        commands.types().register(
            JobSpec.class,
            ArgumentTypeAdapter.wordBuilder(JobSpec.class)
                .parse(id -> runtime.config().job(id))
                .suggestItems(ctx -> runtime.config().jobSuggestions())
                .onInvalidKey("command.invalid-job", "job")
                .build()
        );
        commands.types().register(
            UpgradeModuleService.ModuleSpec.class,
            ArgumentTypeAdapter.wordBuilder(UpgradeModuleService.ModuleSpec.class)
                .parse(UpgradeModuleService::find)
                .suggestItems(ctx -> runtime.config().moduleSuggestions(ctx.locale()))
                .onInvalidKey("admin.upgrade-unknown", "module")
                .build()
        );

        commands.register("core", new PlayerCommands());
        commands.register("core", new AdminCommands());
    }

    @Command(name = "${cmd.player}", aliases = {"${cmd.playerAliases}"}, desc = "${cmd.playerDesc}", permission = "aetherminions.use", autoHelp = true)
    final class PlayerCommands {

        @Sub(value = "", desc = "command.desc.root")
        public void root(Player player) {
            menuEngine.openMainMenu(player);
        }

        @Sub(value = "list|menu", category = "minion", desc = "command.desc.list")
        public void list(Player player) {
            menuEngine.openMyMinionsMenu(player);
        }

        @Sub(value = "shop", category = "minion", desc = "command.desc.shop")
        public void shop(Player player) {
            menuEngine.openShopMenu(player);
        }

        @Sub(value = "openinv <index>", category = "minion", desc = "command.desc.openinv")
        @Perm("aetherminions.command.openinv")
        public Reply openInv(Player player, @Arg(min = 1, max = 1000) int index) {
            var owned = new ArrayList<>(runtime.snapshotsByOwner(player.getUniqueId()));
            owned.sort(Comparator.comparing(MinionSnapshot::jobId)
                .thenComparing(MinionSnapshot::displayName)
                .thenComparing(MinionSnapshot::id));
            if (index < 1 || index > owned.size()) {
                return Reply.error("minion.not-found");
            }
            menuEngine.openStorageDirect(player, owned.get(index - 1).id());
            return Reply.silent();
        }

        @Sub(value = "logs", category = "minion", desc = "command.desc.logs")
        public void logs(Player player) {
            menuEngine.openLogsMenu(player, false);
        }
    }

    @Command(name = "${cmd.admin}", aliases = {"${cmd.adminAliases}"}, desc = "${cmd.adminDesc}", autoHelp = true)
    final class AdminCommands {

        @Sub(value = "recovery <minion> <decision>", desc = "command.desc.admin-recovery", category = "admin")
        @Perm("aetherminions.admin")
        public void recovery(CommandSender sender, String minionId, String decision) {
            java.util.UUID minion;
            try {
                minion = java.util.UUID.fromString(minionId);
            } catch (IllegalArgumentException invalid) {
                runtime.config().messages().send(sender, "command.recovery-invalid-uuid");
                return;
            }
            if (!"release".equals(decision) && !"discard".equals(decision)) {
                runtime.config().messages().send(sender, "command.recovery-invalid-decision");
                return;
            }
            var actor = runtime.actor(minion);
            if (actor == null) {
                runtime.config().messages().send(sender, "command.recovery-not-found");
                return;
            }
            actor.shard().execute(() -> {
                int entries = actor.resolveSaleReview("release".equals(decision));
                plugin.getLogger().info(sender.getName() + " recorded " + decision + " for " + entries
                        + " settlement recovery entries on minion " + minion);
            });
        }

        @Sub(value = "test-hook delay <gate> <millis>", desc = "command.desc.test-hook-delay", hidden = true)
        @Perm("aetherminions.admin.inspect")
        public void testDelay(CommandSender sender, String gate, int millis) {
            boolean applied = (gate.equals("minions:upgrade") || gate.equals("minions:storage-sale"))
                && runtime.transactions().setTestDelay(gate, millis);
            runtime.config().messages().send(sender,
                applied ? "command.test-delay-set" : "command.test-delay-invalid",
                com.aether.text.TagArgs.of("gate", gate));
        }

        @Sub(value = "", desc = "command.desc.admin-root")
        @Perm("aetherminions.admin.list")
        public void root(Player player) {
            menuEngine.openAdminMinionsMenu(player);
        }

        @Sub(value = "list [target]", category = "inspect", desc = "command.desc.admin-list")
        @Perm("aetherminions.admin.list")
        public void list(Player player, @Nullable OfflinePlayer target) {
            if (target == null) {
                menuEngine.openAdminMinionsMenu(player);
                return;
            }
            menuEngine.openAdminPlayerMinionsMenu(player, target.getUniqueId(),
                target.getName() != null ? target.getName() : target.getUniqueId().toString());
        }

        @Sub(value = "openshop <targets>", category = "admin", desc = "command.desc.admin-openshop")
        @Perm("aetherminions.admin.openshop")
        public Reply openShop(List<Player> targets) {
            for (Player target : targets) {
                menuEngine.openShopMenu(target);
            }
            return Reply.of("admin.opened-shop", "count", targets.size());
        }

        @Sub(value = "logs", category = "inspect", desc = "command.desc.admin-logs")
        @Perm("aetherminions.admin.logs")
        public void logs(Player player) {
            menuEngine.openLogsMenu(player, true);
        }

        @Sub(value = "give <targets> <job> [level] [amount]", category = "admin", desc = "command.desc.admin-give")
        @Perm("aetherminions.admin.give")
        public int give(
            CommandContext ctx,
            List<Player> targets,
            JobSpec job,
            @Arg(def = "1", min = 1, max = 1000) int level,
            @Arg(def = "1", min = 1, max = 2304) int amount
        ) {
            var cmdCfg = runtime.config().main().commands();
            int clampedLevel = Math.max(1, Math.min(Math.min(job.maxLevel(), cmdCfg.maxGiveLevel()), level));
            int clampedAmount = Math.max(1, Math.min(cmdCfg.maxGiveAmount(), amount));
            for (Player target : targets) {
                List<ItemStack> items = new ArrayList<>(clampedAmount);
                for (int i = 0; i < clampedAmount; i++) {
                    items.add(service.buildMinionItem(
                        job.id(), clampedLevel, -1, 0L, 0, null, null, target.getUniqueId(), target.getName()
                    ));
                }
                runtime.scheduler().runForEntity(target, () -> InventoryDrops.giveOrDropAtPlayer(target, items), null);
                ctx.sendKey("admin.gave",
                    "player", target.getName(),
                    "amount", clampedAmount,
                    "job", job.translatedName(),
                    "level", clampedLevel);
            }
            return targets.size();
        }

        @Sub(value = "giveupgrade <targets> <module> [amount]", category = "admin", desc = "command.desc.admin-giveupgrade")
        @Perm("aetherminions.admin.give")
        public Reply giveUpgrade(
            List<Player> targets,
            UpgradeModuleService.ModuleSpec module,
            @Arg(def = "1", min = 1, max = 2304) int amount
        ) {
            int clampedAmount = Math.max(1, Math.min(runtime.config().main().commands().maxGiveAmount(), amount));
            ItemStack stack = UpgradeModuleService.buildModuleItem(
                module, clampedAmount, runtime.config().messages(), runtime.itemFactory()
            );
            for (Player target : targets) {
                runtime.scheduler().runForEntity(
                    target, () -> InventoryDrops.giveOrDropAtPlayer(target, List.of(stack.clone())), null
                );
            }
            return Reply.of("admin.upgrade-gave", "amount", clampedAmount, "module", module.id(), "count", targets.size());
        }

        @Sub(value = "reload", category = "admin", desc = "command.desc.admin-reload")
        @Perm("aetherminions.admin.reload")
        public Reply reload(CommandSender sender) {
            return switch (runtime.reloadAll()) {
                case com.aether.kernel.ReloadReport.Success _ -> Reply.of("admin.reloaded",
                    "jobs", runtime.config().jobs().size(),
                    "skins", runtime.config().skins().size());
                case com.aether.kernel.ReloadReport.AlreadyRunning _ -> Reply.error("common.error");
                case com.aether.kernel.ReloadReport.Failure fail -> {
                    plugin.getSLF4JLogger().warn("Reload failed in module {}: {}", fail.failedModuleId(), fail.message(), fail.cause());
                    yield Reply.error("common.error");
                }
            };
        }

        @Sub(value = "stats", category = "inspect", desc = "command.desc.admin-stats")
        @Perm("aetherminions.admin.inspect")
        public Reply stats(CommandSender sender) {
            return Reply.of("admin.about",
                "version", plugin.getPluginMeta().getVersion(),
                "shards", runtime.shardGroup().shardCount(),
                "minions", runtime.allSnapshots().size());
        }
    }
}
