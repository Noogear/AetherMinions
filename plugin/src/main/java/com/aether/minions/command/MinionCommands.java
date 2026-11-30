package com.aether.minions.command;

import com.aether.minions.config.JobSpec;
import com.aether.minions.config.MessageService;
import com.aether.minions.gui.SparrowMenuEngine;
import com.aether.minions.runtime.MinionRuntime;
import com.aether.minions.service.MinionServiceImpl;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.command.brigadier.argument.ArgumentTypes;
import io.papermc.paper.command.brigadier.argument.resolvers.selector.PlayerSelectorArgumentResolver;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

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

    public void register() {
        plugin.getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> {
            Commands registrar = event.registrar();

            var playerRoot = Commands.literal("minion")
                .requires(src -> src.getSender().hasPermission("aetherminions.use"))
                .executes(ctx -> {
                    Player p = requirePlayer(ctx.getSource().getSender());
                    if (p != null) menuEngine.openMainMenu(p);
                    return Command.SINGLE_SUCCESS;
                })
                .then(Commands.literal("list").executes(ctx -> {
                    Player p = requirePlayer(ctx.getSource().getSender());
                    if (p != null) menuEngine.openMyMinionsMenu(p);
                    return Command.SINGLE_SUCCESS;
                }))
                .then(Commands.literal("menu").executes(ctx -> {
                    Player p = requirePlayer(ctx.getSource().getSender());
                    if (p != null) menuEngine.openMyMinionsMenu(p);
                    return Command.SINGLE_SUCCESS;
                }))
                .then(Commands.literal("shop").executes(ctx -> {
                    Player p = requirePlayer(ctx.getSource().getSender());
                    if (p != null) menuEngine.openShopMenu(p);
                    return Command.SINGLE_SUCCESS;
                }))
                .then(Commands.literal("openinv")
                    .requires(src -> src.getSender().hasPermission("aetherminions.command.openinv"))
                    .then(Commands.argument("index", IntegerArgumentType.integer(1, 1000))
                        .executes(ctx -> {
                            Player p = requirePlayer(ctx.getSource().getSender());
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
                    Player p = requirePlayer(ctx.getSource().getSender());
                    if (p != null) menuEngine.openLogsMenu(p, false);
                    return Command.SINGLE_SUCCESS;
                }))
                .build();

            registrar.register(playerRoot, "打开工偶主控制菜单", List.of("minions", "am", "gongou"));

            var adminRoot = Commands.literal("aetherminions")
                .requires(src -> src.getSender().hasPermission("aetherminions.admin"))
                .executes(ctx -> {
                    Player p = requirePlayer(ctx.getSource().getSender());
                    if (p != null) menuEngine.openAdminMinionsMenu(p);
                    return Command.SINGLE_SUCCESS;
                })
                .then(Commands.literal("list")
                    .requires(src -> src.getSender().hasPermission("aetherminions.admin.list"))
                    .executes(ctx -> {
                        Player p = requirePlayer(ctx.getSource().getSender());
                        if (p != null) menuEngine.openAdminMinionsMenu(p);
                        return Command.SINGLE_SUCCESS;
                    })
                    .then(Commands.argument("player", StringArgumentType.word())
                        .suggests((ctx, builder) -> {
                            String rem = builder.getRemainingLowerCase();
                            for (Player online : Bukkit.getOnlinePlayers()) {
                                if (online.getName().toLowerCase(Locale.ROOT).startsWith(rem)) {
                                    builder.suggest(online.getName());
                                }
                            }
                            return builder.buildFuture();
                        })
                        .executes(ctx -> {
                            Player p = requirePlayer(ctx.getSource().getSender());
                            if (p == null) {
                                return 0;
                            }
                            String targetName = StringArgumentType.getString(ctx, "player");
                            Player onlineTarget = Bukkit.getPlayerExact(targetName);
                            UUID targetId = onlineTarget != null
                                ? onlineTarget.getUniqueId()
                                : Bukkit.getOfflinePlayer(targetName).getUniqueId();
                            menuEngine.openAdminPlayerMinionsMenu(p, targetId, onlineTarget != null ? onlineTarget.getName() : targetName);
                            return Command.SINGLE_SUCCESS;
                        })))
                .then(Commands.literal("openshop")
                    .requires(src -> src.getSender().hasPermission("aetherminions.admin.openshop"))
                    .then(Commands.argument("target", ArgumentTypes.players())
                        .executes(ctx -> {
                            List<Player> targets = ctx.getArgument("target", PlayerSelectorArgumentResolver.class).resolve(ctx.getSource());
                            for (Player target : targets) {
                                menuEngine.openShopMenu(target);
                            }
                            return targets.size();
                        })))
                .then(Commands.literal("logs")
                    .requires(src -> src.getSender().hasPermission("aetherminions.admin.logs"))
                    .executes(ctx -> {
                        Player p = requirePlayer(ctx.getSource().getSender());
                        if (p != null) menuEngine.openLogsMenu(p, true);
                        return Command.SINGLE_SUCCESS;
                    }))
                .then(Commands.literal("giveupgrade")
                    .requires(src -> src.getSender().hasPermission("aetherminions.admin.give"))
                    .then(Commands.argument("target", ArgumentTypes.player())
                        .then(Commands.argument("module", StringArgumentType.word())
                            .suggests((ctx, builder) -> {
                                com.aether.minions.job.UpgradeModuleService.allModules().keySet().forEach(builder::suggest);
                                return builder.buildFuture();
                            })
                            .executes(ctx -> executeGiveUpgrade(ctx.getSource().getSender(),
                                ctx.getArgument("target", PlayerSelectorArgumentResolver.class).resolve(ctx.getSource()),
                                StringArgumentType.getString(ctx, "module"), 1))
                            .then(Commands.argument("amount", IntegerArgumentType.integer(1, 64))
                                .executes(ctx -> executeGiveUpgrade(ctx.getSource().getSender(),
                                    ctx.getArgument("target", PlayerSelectorArgumentResolver.class).resolve(ctx.getSource()),
                                    StringArgumentType.getString(ctx, "module"),
                                    IntegerArgumentType.getInteger(ctx, "amount")))))))
                .then(Commands.literal("reload")
                    .requires(src -> src.getSender().hasPermission("aetherminions.admin.reload"))
                    .executes(ctx -> {
                        runtime.reloadAll();
                        runtime.config().messages().send(
                            ctx.getSource().getSender(),
                            "admin-reloaded",
                            MessageService.unparsed("jobs", String.valueOf(runtime.config().jobs().size())),
                            MessageService.unparsed("skins", String.valueOf(runtime.config().skins().size()))
                        );
                        return Command.SINGLE_SUCCESS;
                    }))
                .then(Commands.literal("stats")
                    .requires(src -> src.getSender().hasPermission("aetherminions.admin.inspect"))
                    .executes(ctx -> {
                        runtime.config().messages().send(
                            ctx.getSource().getSender(),
                            "admin-about",
                            MessageService.unparsed("version", plugin.getPluginMeta().getVersion()),
                            MessageService.unparsed("shards", String.valueOf(runtime.shardGroup().workerCount())),
                            MessageService.unparsed("minions", String.valueOf(runtime.allSnapshots().size()))
                        );
                        return Command.SINGLE_SUCCESS;
                    }))
                .then(Commands.literal("give")
                    .requires(src -> src.getSender().hasPermission("aetherminions.admin.give"))
                    .then(Commands.argument("target", ArgumentTypes.players())
                        .then(Commands.argument("job", StringArgumentType.word())
                            .suggests((ctx, builder) -> {
                                String remaining = builder.getRemainingLowerCase();
                                for (String id : runtime.config().jobs().keySet()) {
                                    if (id.toLowerCase(Locale.ROOT).startsWith(remaining)) {
                                        builder.suggest(id);
                                    }
                                }
                                return builder.buildFuture();
                            })
                            .executes(ctx -> giveMinion(
                                ctx.getSource().getSender(),
                                ctx.getArgument("target", PlayerSelectorArgumentResolver.class).resolve(ctx.getSource()),
                                StringArgumentType.getString(ctx, "job"),
                                1,
                                1
                            ))
                            .then(Commands.argument("level", IntegerArgumentType.integer(1, 100))
                                .executes(ctx -> giveMinion(
                                    ctx.getSource().getSender(),
                                    ctx.getArgument("target", PlayerSelectorArgumentResolver.class).resolve(ctx.getSource()),
                                    StringArgumentType.getString(ctx, "job"),
                                    IntegerArgumentType.getInteger(ctx, "level"),
                                    1
                                ))
                                .then(Commands.argument("amount", IntegerArgumentType.integer(1, 64))
                                    .executes(ctx -> giveMinion(
                                        ctx.getSource().getSender(),
                                        ctx.getArgument("target", PlayerSelectorArgumentResolver.class).resolve(ctx.getSource()),
                                        StringArgumentType.getString(ctx, "job"),
                                        IntegerArgumentType.getInteger(ctx, "level"),
                                        IntegerArgumentType.getInteger(ctx, "amount")
                                    )))))))
                .build();

            registrar.register(adminRoot, "AetherMinions 管理员命令", List.of("aminion", "adminminion", "aminions"));
        });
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
            target.getScheduler().run(plugin, t -> {
                var rem = target.getInventory().addItem(items.toArray(ItemStack[]::new));
                if (!rem.isEmpty()) {
                    for (ItemStack s : rem.values()) {
                        target.getWorld().dropItemNaturally(target.getLocation(), s);
                    }
                }
            }, null);
            runtime.config().messages().send(
                sender,
                "admin-gave",
                MessageService.unparsed("player", target.getName()),
                MessageService.unparsed("amount", String.valueOf(amount)),
                MessageService.unparsed("job", job.translatedName()),
                MessageService.unparsed("level", String.valueOf(clampedLevel))
            );
        }
        return targets.size();
    }

    private Player requirePlayer(CommandSender sender) {
        if (sender instanceof Player player) {
            return player;
        }
        runtime.config().messages().send(sender, "common.player-only");
        return null;
    }

    private int executeGiveUpgrade(CommandSender sender, List<Player> targets, String moduleId, int amount) {
        ItemStack stack = com.aether.minions.job.UpgradeModuleService.buildModuleItem(moduleId, amount);
        if (stack == null) {
            sender.sendMessage("Unknown upgrade module: " + moduleId);
            return 0;
        }
        for (Player target : targets) {
            target.getScheduler().run(plugin, t ->
                {
                    var rem = target.getInventory().addItem(stack.clone());
                    for (ItemStack left : rem.values()) {
                        target.getWorld().dropItemNaturally(target.getLocation(), left);
                    }
                }, null);
        }
        sender.sendMessage("Gave " + amount + "x " + moduleId + " to " + targets.size() + " player(s).");
        return Command.SINGLE_SUCCESS;
    }
}
