package com.aether.minions.command;

import com.aether.command.AetherCommandRegistrar;
import com.aether.command.CommandHelpers;
import com.aether.config.paper.MessageBundle;
import com.aether.minions.config.JobSpec;
import com.aether.minions.gui.SparrowMenuEngine;
import com.aether.minions.runtime.MinionRuntime;
import com.aether.minions.service.MinionServiceImpl;
import com.aether.item.InventoryDrops;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.command.brigadier.argument.ArgumentTypes;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Paper 1.21.4+ native Brigadier command registrar for {@code /minion} and {@code /aminion}.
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

    public void register(AetherCommandRegistrar registrar) {
        var cmdCfg = runtime.config().main().commands();
        var playerRoot = Commands.literal(cmdCfg.playerCommand())
            .requires(CommandHelpers.permission("aetherminions.use"))
            .executes(ctx -> {
                Player p = requirePlayer(ctx);
                if (p != null) menuEngine.openMainMenu(p);
                return Command.SINGLE_SUCCESS;
            })
            .then(Commands.literal("list").executes(ctx -> {
                Player p = requirePlayer(ctx);
                if (p != null) menuEngine.openMyMinionsMenu(p);
                return Command.SINGLE_SUCCESS;
            }))
            .then(Commands.literal("menu").executes(ctx -> {
                Player p = requirePlayer(ctx);
                if (p != null) menuEngine.openMyMinionsMenu(p);
                return Command.SINGLE_SUCCESS;
            }))
            .then(Commands.literal("shop").executes(ctx -> {
                Player p = requirePlayer(ctx);
                if (p != null) menuEngine.openShopMenu(p);
                return Command.SINGLE_SUCCESS;
            }))
            .then(Commands.literal("openinv")
                .requires(CommandHelpers.permission("aetherminions.command.openinv"))
                .then(Commands.argument("index", IntegerArgumentType.integer(1, 1000))
                    .executes(ctx -> {
                        Player p = requirePlayer(ctx);
                        if (p == null) {
                            return 0;
                        }
                        int index = IntegerArgumentType.getInteger(ctx, "index");
                        var owned = new ArrayList<>(runtime.snapshotsByOwner(p.getUniqueId()));
                        owned.sort(Comparator.comparing(com.aether.minions.api.model.MinionSnapshot::jobId)
                            .thenComparing(com.aether.minions.api.model.MinionSnapshot::displayName)
                            .thenComparing(com.aether.minions.api.model.MinionSnapshot::id));
                        if (index < 1 || index > owned.size()) {
                            runtime.config().messages().send(p, "minion.not-found");
                            return 0;
                        }
                        menuEngine.openStorageDirect(p, owned.get(index - 1).id());
                        return Command.SINGLE_SUCCESS;
                    })))
            .then(Commands.literal("logs").executes(ctx -> {
                Player p = requirePlayer(ctx);
                if (p != null) menuEngine.openLogsMenu(p, false);
                return Command.SINGLE_SUCCESS;
            }));

        registrar.register(playerRoot, cmdCfg.playerDescription(), cmdCfg.playerAliases());

        var adminRoot = Commands.literal(cmdCfg.adminCommand())
            .requires(src -> src.getSender().hasPermission("aetherminions.admin")
                || src.getSender().hasPermission("aetherminions.admin.list")
                || src.getSender().hasPermission("aetherminions.admin.openshop")
                || src.getSender().hasPermission("aetherminions.admin.logs")
                || src.getSender().hasPermission("aetherminions.admin.give")
                || src.getSender().hasPermission("aetherminions.admin.reload")
                || src.getSender().hasPermission("aetherminions.admin.inspect"))
            .executes(ctx -> {
                Player p = requirePlayer(ctx);
                if (p != null) menuEngine.openAdminMinionsMenu(p);
                return Command.SINGLE_SUCCESS;
            })
            .then(Commands.literal("list")
                .requires(CommandHelpers.permission("aetherminions.admin.list"))
                .executes(ctx -> {
                    Player p = requirePlayer(ctx);
                    if (p != null) menuEngine.openAdminMinionsMenu(p);
                    return Command.SINGLE_SUCCESS;
                })
                .then(Commands.argument("player", StringArgumentType.word())
                    .suggests((ctx, builder) -> CommandHelpers.suggestOnlinePlayers(builder))
                    .executes(ctx -> {
                        Player p = requirePlayer(ctx);
                        if (p == null) {
                            return 0;
                        }
                        String targetName = StringArgumentType.getString(ctx, "player");
                        Player onlineTarget = Bukkit.getPlayerExact(targetName);
                        OfflinePlayer target = onlineTarget != null
                            ? onlineTarget
                            : Bukkit.getOfflinePlayerIfCached(targetName);
                        if (target == null) {
                            runtime.config().messages().send(p, "common.player-not-found",
                                MessageBundle.unparsed("player", targetName));
                            return 0;
                        }
                        menuEngine.openAdminPlayerMinionsMenu(p, target.getUniqueId(),
                            target.getName() != null ? target.getName() : targetName);
                        return Command.SINGLE_SUCCESS;
                    })))
            .then(Commands.literal("openshop")
                .requires(CommandHelpers.permission("aetherminions.admin.openshop"))
                .then(Commands.argument("target", ArgumentTypes.players())
                    .executes(ctx -> {
                        List<Player> targets = CommandHelpers.resolvePlayers(ctx, "target");
                        for (Player target : targets) {
                            menuEngine.openShopMenu(target);
                        }
                        return targets.size();
                    })))
            .then(Commands.literal("logs")
                .requires(CommandHelpers.permission("aetherminions.admin.logs"))
                .executes(ctx -> {
                    Player p = requirePlayer(ctx);
                    if (p != null) menuEngine.openLogsMenu(p, true);
                    return Command.SINGLE_SUCCESS;
                }))
            .then(Commands.literal("giveupgrade")
                .requires(CommandHelpers.permission("aetherminions.admin.give"))
                .then(Commands.argument("target", ArgumentTypes.player())
                    .then(Commands.argument("module", StringArgumentType.word())
                        .suggests((ctx, builder) -> CommandHelpers.suggestMatching(
                            com.aether.minions.job.UpgradeModuleService.allModules().keySet(), builder))
                        .executes(ctx -> executeGiveUpgrade(ctx.getSource().getSender(),
                            CommandHelpers.resolvePlayers(ctx, "target"),
                            StringArgumentType.getString(ctx, "module"), 1))
                        .then(Commands.argument("amount", IntegerArgumentType.integer(1, cmdCfg.maxGiveAmount()))
                            .executes(ctx -> executeGiveUpgrade(ctx.getSource().getSender(),
                                CommandHelpers.resolvePlayers(ctx, "target"),
                                StringArgumentType.getString(ctx, "module"),
                                IntegerArgumentType.getInteger(ctx, "amount")))))))
            .then(Commands.literal("reload")
                .requires(CommandHelpers.permission("aetherminions.admin.reload"))
                .executes(ctx -> {
                    runtime.reloadAll();
                    runtime.config().messages().send(
                        ctx.getSource().getSender(),
                        "admin.reloaded",
                        MessageBundle.unparsed("jobs", String.valueOf(runtime.config().jobs().size())),
                        MessageBundle.unparsed("skins", String.valueOf(runtime.config().skins().size()))
                    );
                    return Command.SINGLE_SUCCESS;
                }))
            .then(Commands.literal("stats")
                .requires(CommandHelpers.permission("aetherminions.admin.inspect"))
                .executes(ctx -> {
                    runtime.config().messages().send(
                        ctx.getSource().getSender(),
                        "admin.about",
                        MessageBundle.unparsed("version", plugin.getPluginMeta().getVersion()),
                        MessageBundle.unparsed("shards", String.valueOf(runtime.shardGroup().shardCount())),
                        MessageBundle.unparsed("minions", String.valueOf(runtime.allSnapshots().size()))
                    );
                    return Command.SINGLE_SUCCESS;
                }))
            .then(Commands.literal("give")
                .requires(CommandHelpers.permission("aetherminions.admin.give"))
                .then(Commands.argument("target", ArgumentTypes.players())
                    .then(Commands.argument("job", StringArgumentType.word())
                        .suggests((ctx, builder) -> CommandHelpers.suggestMatching(
                            runtime.config().jobs().keySet(), builder))
                        .executes(ctx -> giveMinion(
                            ctx.getSource().getSender(),
                            CommandHelpers.resolvePlayers(ctx, "target"),
                            StringArgumentType.getString(ctx, "job"),
                            1,
                            1
                        ))
                        .then(Commands.argument("level", IntegerArgumentType.integer(1, cmdCfg.maxGiveLevel()))
                            .executes(ctx -> giveMinion(
                                ctx.getSource().getSender(),
                                CommandHelpers.resolvePlayers(ctx, "target"),
                                StringArgumentType.getString(ctx, "job"),
                                IntegerArgumentType.getInteger(ctx, "level"),
                                1
                            ))
                            .then(Commands.argument("amount", IntegerArgumentType.integer(1, cmdCfg.maxGiveAmount()))
                                .executes(ctx -> giveMinion(
                                    ctx.getSource().getSender(),
                                    CommandHelpers.resolvePlayers(ctx, "target"),
                                    StringArgumentType.getString(ctx, "job"),
                                    IntegerArgumentType.getInteger(ctx, "level"),
                                    IntegerArgumentType.getInteger(ctx, "amount")
                                )))))));

        registrar.register(adminRoot, cmdCfg.adminDescription(), cmdCfg.adminAliases());
    }

    private int giveMinion(
        CommandSender sender,
        List<Player> targets,
        String jobId,
        int level,
        int amount
    ) {
        JobSpec job = runtime.config().job(jobId);
        if (job == null) {
            runtime.config().messages().send(sender, "minion.not-found");
            return 0;
        }
        int clampedLevel = Math.max(1, Math.min(job.maxLevel(), level));
        for (Player target : targets) {
            List<ItemStack> items = new ArrayList<>(amount);
            for (int i = 0; i < amount; i++) {
                items.add(service.buildMinionItem(
                    job.id(),
                    clampedLevel,
                    -1,
                    0L,
                    0,
                    null,
                    null,
                    target.getUniqueId(),
                    target.getName()
                ));
            }
            runtime.scheduler().runForEntity(target, () -> InventoryDrops.giveOrDropAtPlayer(target, items), null);
            runtime.config().messages().send(
                sender,
                "admin.gave",
                MessageBundle.unparsed("player", target.getName()),
                MessageBundle.unparsed("amount", String.valueOf(amount)),
                MessageBundle.unparsed("job", job.translatedName()),
                MessageBundle.unparsed("level", String.valueOf(clampedLevel))
            );
        }
        return targets.size();
    }

    private Player requirePlayer(com.mojang.brigadier.context.CommandContext<io.papermc.paper.command.brigadier.CommandSourceStack> ctx) {
        return CommandHelpers.requirePlayer(ctx, sender -> runtime.config().messages().send(sender, "common.player-only"));
    }

    private int executeGiveUpgrade(CommandSender sender, List<Player> targets, String moduleId, int amount) {
        ItemStack stack = com.aether.minions.job.UpgradeModuleService.buildModuleItem(
            moduleId, amount, runtime.config().messages());
        if (stack == null) {
            runtime.config().messages().send(sender, "admin.upgrade-unknown",
                MessageBundle.unparsed("module", moduleId));
            return 0;
        }
        for (Player target : targets) {
            runtime.scheduler().runForEntity(
                target,
                () -> InventoryDrops.giveOrDropAtPlayer(target, List.of(stack.clone())),
                null
            );
        }
        runtime.config().messages().send(
            sender,
            "admin.upgrade-gave",
            MessageBundle.unparsed("amount", String.valueOf(amount)),
            MessageBundle.unparsed("module", moduleId),
            MessageBundle.unparsed("count", String.valueOf(targets.size()))
        );
        return Command.SINGLE_SUCCESS;
    }
}
