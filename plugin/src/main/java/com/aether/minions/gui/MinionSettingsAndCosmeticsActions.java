package com.aether.minions.gui;

import com.aether.config.paper.MessageBundle;
import com.aether.economy.ledger.TxChannel;
import com.aether.action.ActionResult;
import com.aether.gui.menu.MenuRegistry;
import com.aether.minions.actor.MinionActor;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.config.CosmeticsConfig;
import com.aether.minions.hook.MachineDeposits;
import com.aether.minions.runtime.MinionRuntime;
import com.aether.packet.ParticleEmitter;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;

import java.util.Locale;
import java.util.UUID;

/**
 * Minion settings, rename, trusted-user social management, and skin/particle cosmetic actions.
 */
final class MinionSettingsAndCosmeticsActions {

    private final SparrowMenuEngine engine;
    private final MinionRuntime runtime;

    MinionSettingsAndCosmeticsActions(SparrowMenuEngine engine, MinionRuntime runtime) {
        this.engine = engine;
        this.runtime = runtime;
    }

    void register(MenuRegistry registry) {
        registry.registerAction("toggle-working", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            Player player = ctx.player();
            actor.shard().execute(() -> {
                actor.toggleWorking(player.getUniqueId(), player.getName());
                boolean working = actor.snapshot().settings().working();
                runtime.scheduler().runForEntity(player, () -> {
                    runtime.config().messages().send(player, working ? "setting.working" : "setting.paused");
                    runtime.config().playSound(player, "toggle-working");
                }, null);
            });
        }, MenuSupport.MINION_ACTOR);

        registry.registerAction("toggle-hologram", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            Player player = ctx.player();
            actor.shard().execute(() -> {
                actor.toggleHologram(player.getUniqueId(), player.getName());
                boolean enabled = actor.snapshot().settings().hologramEnabled();
                runtime.scheduler().runForEntity(player, () -> {
                    runtime.config().messages().send(player, enabled ? "setting.hologram-enabled" : "setting.hologram-disabled");
                    runtime.config().playSound(player, "toggle-hologram");
                }, null);
            });
        }, MenuSupport.MINION_ACTOR);

        registry.registerAction("toggle-particle", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            Player player = ctx.player();
            actor.shard().execute(() -> {
                actor.toggleParticle();
                boolean enabled = actor.snapshot().settings().particleEnabled();
                runtime.scheduler().runForEntity(player, () -> {
                    runtime.config().messages().send(player, enabled ? "setting.particle-enabled" : "setting.particle-disabled");
                    runtime.config().playSound(player, "toggle-particle");
                }, null);
            });
        }, MenuSupport.MINION_ACTOR);

        registry.registerAction("toggle-storage", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            Player player = ctx.player();
            actor.shard().execute(() -> {
                actor.toggleStorage();
                boolean enabled = actor.snapshot().settings().storageEnabled();
                runtime.scheduler().runForEntity(player, () -> {
                    runtime.config().messages().send(player, enabled ? "setting.storage-enabled" : "setting.storage-disabled");
                    runtime.config().playSound(player, "toggle-storage");
                }, null);
            });
        }, MenuSupport.MINION_ACTOR);

        registry.registerAction("rename", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            Player player = ctx.player();
            MessageBundle msgs = runtime.config().messages();
            engine.openTextPrompt(
                ctx.window(),
                player,
                msgs.render(player.locale(), "ui-labels.prompt-rename-title"),
                actor.snapshot().displayName(),
                typed -> {
                    int maxLen = runtime.config().main().gameplay().maxNameLength();
                    if (typed.length() > maxLen) {
                        msgs.send(player, "minion.name-too-long", MessageBundle.unparsed("max", String.valueOf(maxLen)));
                        return false;
                    }
                    actor.shard().execute(() -> actor.rename(player.getUniqueId(), player.getName(), typed));
                    msgs.send(player, "minion.renamed", MessageBundle.unparsed("name", typed));
                    runtime.config().playSound(player, "renamed");
                    return true;
                }
            );
        }, MenuSupport.MINION_ACTOR);

        registry.registerAction("reset-name", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            Player player = ctx.player();
            actor.shard().execute(() -> {
                actor.resetName(player.getUniqueId(), player.getName());
                String reset = actor.snapshot().displayName();
                runtime.scheduler().runForEntity(player, () -> {
                    runtime.config().messages().send(player, "minion.renamed", MessageBundle.unparsed("name", reset));
                    runtime.config().playSound(player, "renamed");
                }, null);
            });
        }, MenuSupport.MINION_ACTOR);

        registry.registerAction("remove-trusted-user", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            UUID targetId = ctx.require(MenuSupport.TRUSTED_ID);
            String targetName = ctx.require(MenuSupport.TRUSTED_NAME);
            Player player = ctx.player();
            if (!actor.snapshot().ownerId().equals(player.getUniqueId()) && !player.hasPermission("aetherminions.admin")) {
                runtime.config().messages().send(player, "common.no-permission");
                return ActionResult.FAIL;
            }
            actor.shard().execute(() -> actor.removeTrusted(player.getUniqueId(), player.getName(), targetId, targetName));
            runtime.config().messages().send(player, "trust.removed", MessageBundle.unparsed("target", targetName));
            runtime.config().playSound(player, "trust-removed");
            return ActionResult.CONTINUE;
        }, MenuSupport.MINION_ACTOR, MenuSupport.TRUSTED_ID, MenuSupport.TRUSTED_NAME);

        registry.registerAction("add-user", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            Player player = ctx.player();
            MessageBundle msgs = runtime.config().messages();
            Locale loc = player.locale();
            engine.openTextPrompt(
                ctx.window(),
                player,
                msgs.render(loc, "ui-labels.prompt-trust-title"),
                msgs.raw(loc, "ui-labels.prompt-trust-initial-text"),
                targetName -> {
                    UUID targetUuid = null;
                    String resolvedName = targetName;
                    Player onlineTarget = Bukkit.getPlayerExact(targetName);
                    if (onlineTarget != null) {
                        targetUuid = onlineTarget.getUniqueId();
                        resolvedName = onlineTarget.getName();
                    } else if (runtime.config().main().gameplay().allowOfflineTrust()) {
                        var identityCache = runtime.playerIdentityCache();
                        targetUuid = identityCache != null ? identityCache.findUuid(targetName).orElse(null) : null;
                        if (targetUuid != null) {
                            resolvedName = identityCache.findName(targetUuid).orElse(targetName);
                        } else {
                            OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(targetName);
                            if (cached != null) {
                                targetUuid = cached.getUniqueId();
                                if (cached.getName() != null) resolvedName = cached.getName();
                            }
                        }
                    }
                    if (targetUuid == null) {
                        msgs.send(player, "common.player-not-found", MessageBundle.unparsed("player", targetName));
                        runtime.config().playSound(player, "error");
                        return false;
                    }
                    MinionSnapshot cur = actor.snapshot();
                    if (targetUuid.equals(cur.ownerId()) || cur.trustedPlayers().contains(targetUuid)) {
                        msgs.send(player, "trust.already");
                        runtime.config().playSound(player, "error");
                        return false;
                    }
                    UUID finalTargetUuid = targetUuid;
                    String finalResolvedName = resolvedName;
                    actor.shard().execute(() -> actor.addTrusted(player.getUniqueId(), player.getName(), finalTargetUuid, finalResolvedName));
                    msgs.send(player, "trust.added", MessageBundle.unparsed("target", finalResolvedName));
                    runtime.config().playSound(player, "trust-added");
                    return true;
                }
            );
        }, MenuSupport.MINION_ACTOR);

        registry.registerAction("select-skin", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            String skinId = ctx.require(MenuSupport.SKIN_ID);
            CosmeticsConfig.SkinEntry skin = ctx.require(MenuSupport.SKIN_ENTRY);
            Boolean unlocked = ctx.get(MenuSupport.SKIN_UNLOCKED);
            Player player = ctx.player();
            if (!Boolean.TRUE.equals(unlocked)) {
                runtime.config().messages().send(player, "setting.skin-invalid");
                runtime.config().playSound(player, "error");
                return ActionResult.FAIL;
            }
            actor.shard().execute(() -> actor.applySkin(player.getUniqueId(), player.getName(), skinId));
            runtime.config().messages().send(player, "setting.skin-changed", MessageBundle.parsed("skin", skin.displayName()));
            runtime.config().playSound(player, "skin-changed");
            return ActionResult.CONTINUE;
        }, MenuSupport.MINION_ACTOR, MenuSupport.SKIN_ID, MenuSupport.SKIN_ENTRY);

        registry.registerAction("reset-skin", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            Player player = ctx.player();
            actor.shard().execute(() -> actor.applySkin(player.getUniqueId(), player.getName(), null));
            String defaultLbl = runtime.config().messages().raw(player.locale(), "ui-labels.state-default");
            runtime.config().messages().send(player, "setting.skin-changed", MessageBundle.unparsed("skin", defaultLbl));
            runtime.config().playSound(player, "skin-changed");
        }, MenuSupport.MINION_ACTOR);

        registry.registerAction("select-particle", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            String particleName = ctx.require(MenuSupport.PARTICLE_NAME);
            Player player = ctx.player();
            Boolean unlocked = ctx.get(MenuSupport.PARTICLE_UNLOCKED);
            if (Boolean.FALSE.equals(unlocked)) {
                runtime.config().messages().send(player, "common.no-permission");
                runtime.config().playSound(player, "error");
                return ActionResult.FAIL;
            }
            CosmeticsConfig.ParticleEntry pEntry = ctx.get(MenuSupport.PARTICLE_ENTRY);
            double price = pEntry != null ? pEntry.price() : 0.0;
            if (price > 0.0 && !MachineDeposits.chargePlayer(
                runtime.ledger(), player, actor.snapshot().position(), price, TxChannel.MANUAL_GUI, "minion_particle:" + particleName)) {
                runtime.config().messages().send(player, "shop.no-money", MessageBundle.unparsed("price", runtime.config().formatMoney(price)));
                runtime.config().playSound(player, "error");
                return ActionResult.FAIL;
            }
            actor.shard().execute(() -> actor.setParticle(particleName));
            String display = pEntry != null ? pEntry.effectiveDisplayName() : particleName;
            runtime.config().messages().send(player, "setting.particle-changed", MessageBundle.parsed("particle", display));
            runtime.config().playSound(player, "particle-changed");
            return ActionResult.CONTINUE;
        }, MenuSupport.MINION_ACTOR, MenuSupport.PARTICLE_NAME);

        registry.registerAction("preview-particle", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            String particleName = ctx.require(MenuSupport.PARTICLE_NAME);
            CosmeticsConfig.ParticleEntry pEntry = ctx.get(MenuSupport.PARTICLE_ENTRY);
            Player player = ctx.player();
            Location target = actor.snapshot().position().toCenterLocation();
            if (target != null) target.add(0.0, 1.15, 0.0);
            if (!ParticleEmitter.previewForPlayer(player, particleName, target, 14)) {
                runtime.config().messages().send(player, "setting.particle-invalid", MessageBundle.unparsed("particle", particleName));
                runtime.config().playSound(player, "error");
                return ActionResult.FAIL;
            }
            String display = pEntry != null ? pEntry.effectiveDisplayName() : particleName;
            runtime.config().messages().send(player, "setting.particle-previewed", MessageBundle.parsed("particle", display));
            runtime.config().playSound(player, "particle-preview");
            return ActionResult.CONTINUE;
        }, MenuSupport.MINION_ACTOR, MenuSupport.PARTICLE_NAME);
    }
}
