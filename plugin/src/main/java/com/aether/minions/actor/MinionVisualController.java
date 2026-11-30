package com.aether.minions.actor;
import com.aether.minions.api.appearance.ItemTemplateSpec;
import com.aether.minions.api.appearance.MinionSkinSpec;
import com.aether.minions.api.appearance.SkinSource;
import com.aether.minions.api.event.MinionFeedEvent;
import com.aether.minions.api.event.MinionSellEvent;
import com.aether.minions.api.event.MinionUpgradeEvent;
import com.aether.minions.api.event.MinionWorkCompleteEvent;
import com.aether.runtime.spatial.BlockPos;
import com.aether.minions.api.model.EntityModelType;
import com.aether.minions.api.model.MinionFacing;
import com.aether.minions.api.model.MinionLogEntry;
import com.aether.minions.api.model.MinionLogType;
import com.aether.minions.api.model.MinionSettings;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.api.model.MinionStorageEntry;
import com.aether.minions.api.model.MinionUpgradeEntry;
import com.aether.minions.job.ToolSupport;
import com.aether.common.metrics.SlidingSalesTracker;
import com.aether.common.format.NumberFormatUtil;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import com.aether.minions.appearance.ItemFactory;
import com.aether.minions.appearance.SkinService;
import com.aether.minions.config.JobSpec;
import com.aether.minions.config.MainConfig;
import com.aether.config.paper.MessageBundle;
import com.aether.minions.config.MinionPoseSpec;
import com.aether.minions.config.PluginConfig;
import com.aether.minions.config.SkinsConfig;
import com.aether.minions.job.JobServices;
import com.aether.minions.job.JobStrategy;
import com.aether.minions.job.RegionJobSupport;
import com.aether.minions.packet.AnimationStyle;
import com.aether.packet.EntityIdAllocator;
import com.aether.minions.packet.MinionSceneNode;
import com.aether.packet.PacketInteractionRouter;
import com.aether.minions.runtime.WorkerShard;
import com.aether.minions.storage.MinionStorage;
import com.github.retrooper.packetevents.protocol.player.EquipmentSlot;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;
import java.text.DecimalFormat;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Scene appearance, skin, equipment, hologram, and snapshot controller extracted from {@link MinionActor}.
 */
final class MinionVisualController {

    private final MinionActor actor;

    MinionVisualController(MinionActor actor) {
        this.actor = actor;
    }

    void applyVisualStateInitial() {
        if (actor.sceneNode == null) {
            return;
        }
        MainConfig main = actor.services.config().main();
        actor.sceneNode.applyHologramSettings(main.hologram());
        actor.sceneNode.configurePoseAndStyle(resolveAnimationStyle(), resolveRestingPose(), main.gameplay().visuals());
        if (actor.entityIdAllocator != null && resolveDesiredModel() != actor.sceneNode.modelType()) {
            actor.sceneNode.replaceModelIfNeeded(resolveDesiredModel(), null, buildEquipmentPacketMap(), actor.entityIdAllocator);
        } else {
            applyEquipmentToSceneNode();
        }
        syncVisualAndAlertState(main, resolveLevelSpec());
        refreshHologram(false);
        resolvePlayerSkinAsyncIfNeeded(resolveDesiredModel(), resolveDesiredSkinSource());
    }

    void resolveAndApplySceneAppearance() {
        if (actor.sceneNode == null || actor.entityIdAllocator == null) {
            return;
        }
        MainConfig main = actor.services.config().main();
        actor.sceneNode.applyHologramSettings(main.hologram());
        actor.sceneNode.configurePoseAndStyle(resolveAnimationStyle(), resolveRestingPose(), main.gameplay().visuals());

        EntityModelType nextType = resolveDesiredModel();
        SkinSource skinSource = resolveDesiredSkinSource();
        EnumMap<EquipmentSlot, com.github.retrooper.packetevents.protocol.item.ItemStack> eq = buildEquipmentPacketMap();
        UserProfile profile = nextType == EntityModelType.PLAYER && actor.services.skinService() != null
            ? actor.services.skinService().buildUserProfile(
                actor.sceneNode.primary().uuid(),
                actor.services.skinService().resolveInstant(skinSource, actor.ownerId, actor.ownerName)
            )
            : null;

        int oldPrimaryId = actor.sceneNode.primary().entityId();
        boolean swapped = actor.sceneNode.replaceModelIfNeeded(nextType, profile, eq, actor.entityIdAllocator);
        if (swapped) {
            PacketInteractionRouter router = actor.services.interactionRouter();
            if (router != null) {
                router.unregisterAll(oldPrimaryId);
                router.registerEntity(actor.sceneNode.primary().entityId(), actor.id);
            }
            actor.services.syncModelReplacement(actor.sceneNode, oldPrimaryId, actor.shard);
        } else {
            flushDirtyNodePackets();
        }
        actor.services.syncHologramToggle(actor.sceneNode);
        syncVisualAndAlertState(main, resolveLevelSpec());
        refreshHologram(false);
        resolvePlayerSkinAsyncIfNeeded(nextType, skinSource);
    }

    void syncVisualAndAlertState(MainConfig main, @Nullable JobSpec.JobLevelSpec lv) {
        if (actor.sceneNode == null) {
            return;
        }
        MinionSceneNode.VisualState nextState;
        if (!actor.settings.working()) {
            nextState = MinionSceneNode.VisualState.PAUSED;
        } else if (!main.gameplay().disableHunger() && actor.hunger <= 0) {
            nextState = MinionSceneNode.VisualState.HUNGRY;
        } else if (lv != null
            && actor.strategy.requiresAvailableStorage()
            && !lv.autoSell()
            && actor.settings.storageEnabled()
            && actor.linkedChest == null
            && actor.remainingStorageCapacity(lv) <= 0
            && main.gameplay().overflowPolicy() == MainConfig.OverflowPolicy.PAUSE) {
            nextState = MinionSceneNode.VisualState.STORAGE_FULL;
        } else {
            nextState = MinionSceneNode.VisualState.WORKING;
        }

        boolean alertToggled = actor.sceneNode.updateVisualAndAlertState(nextState, main.hologram(), actor.services.itemFactory());
        actor.lastVisualState = nextState;
        flushDirtyNodePackets();
        if (alertToggled) {
            actor.services.syncAlertIconToggle(actor.sceneNode);
        } else if (actor.sceneNode.isAlertIconVisible()) {
            actor.services.refreshHologramViewers(actor.sceneNode);
        }
    }

    @Nullable JobSpec.JobLevelSpec resolveLevelSpec() {
        JobSpec job = resolveJobSpec();
        return job != null ? job.levelConfig(actor.level) : null;
    }

    AnimationStyle resolveAnimationStyle() {
        if (actor.skinId != null) {
            SkinsConfig.SkinEntry skin = actor.services.config().skinEntries().get(actor.skinId.toLowerCase(Locale.ROOT));
            if (skin != null && skin.animationStyle() != null && !skin.animationStyle().isBlank()) {
                try {
                    return AnimationStyle.valueOf(skin.animationStyle().trim().toUpperCase(Locale.ROOT).replace('-', '_'));
                } catch (IllegalArgumentException ignored) {
                }
            }
        }
        JobSpec job = resolveJobSpec();
        return job != null ? job.animationStyle() : AnimationStyle.SWING;
    }

    @Nullable MinionPoseSpec resolveRestingPose() {
        if (actor.skinId != null) {
            SkinsConfig.SkinEntry skin = actor.services.config().skinEntries().get(actor.skinId.toLowerCase(Locale.ROOT));
            if (skin != null && skin.pose() != null) {
                return skin.pose();
            }
        }
        JobSpec job = resolveJobSpec();
        return job != null ? job.restingPose() : null;
    }

    void resolvePlayerSkinAsyncIfNeeded(EntityModelType modelType, @Nullable SkinSource source) {
        if (modelType != EntityModelType.PLAYER || source == null || actor.services.skinService() == null || actor.sceneNode == null) {
            return;
        }
        SkinService.ResolvedSkin instant = actor.services.skinService().resolveInstant(source, actor.ownerId, actor.ownerName);
        if (instant != null) {
            actor.sceneNode.primary().setPlayerProfile(actor.services.skinService().buildUserProfile(actor.sceneNode.primary().uuid(), instant));
            return;
        }
        actor.services.skinService().resolveAsync(source, actor.ownerId, actor.ownerName).thenAccept(opt -> {
            if (opt.isEmpty()) {
                return;
            }
            actor.shard.execute(() -> {
                if (actor.sceneNode.modelType() != EntityModelType.PLAYER) {
                    return;
                }
                int oldId = actor.sceneNode.primary().entityId();
                UserProfile resolvedProfile = actor.services.skinService().buildUserProfile(actor.sceneNode.primary().uuid(), opt.get());
                actor.sceneNode.primary().setPlayerProfile(resolvedProfile);
                actor.services.syncModelReplacement(actor.sceneNode, oldId, actor.shard);
            });
        });
    }

    void applyEquipmentToSceneNode() {
        if (actor.sceneNode == null) {
            return;
        }
        actor.sceneNode.primary().setEquipmentMap(buildEquipmentPacketMap());
        flushDirtyNodePackets();
    }

    EnumMap<EquipmentSlot, com.github.retrooper.packetevents.protocol.item.ItemStack> buildEquipmentPacketMap() {
        EnumMap<EquipmentSlot, com.github.retrooper.packetevents.protocol.item.ItemStack> map = new EnumMap<>(EquipmentSlot.class);
        ItemFactory factory = actor.services.itemFactory();
        JobSpec job = resolveJobSpec();
        if (factory == null || job == null) {
            return map;
        }

        MinionSkinSpec skin = actor.skinId != null ? actor.services.config().skins().get(actor.skinId.toLowerCase()) : null;
        JobSpec.ArmorSpec baseArmor = job.armor();
        JobSpec.JobLevelSpec lv = job.levelConfig(actor.level);

        ItemTemplateSpec helmet = skin != null && skin.helmet() != null ? skin.helmet() : baseArmor.helmet();
        ItemTemplateSpec chest = skin != null && skin.chestplate() != null ? skin.chestplate() : baseArmor.chestplate();
        ItemTemplateSpec legs = skin != null && skin.leggings() != null ? skin.leggings() : baseArmor.leggings();
        ItemTemplateSpec boots = skin != null && skin.boots() != null ? skin.boots() : baseArmor.boots();

        EntityModelType targetModel = resolveDesiredModel();
        if (targetModel == EntityModelType.ARMOR_STAND) {
            putEquip(map, EquipmentSlot.HELMET, factory.buildPacketItem(helmet, actor.ownerId, actor.ownerName));
        }
        putEquip(map, EquipmentSlot.CHEST_PLATE, factory.buildPacketItem(chest, actor.ownerId, actor.ownerName));
        putEquip(map, EquipmentSlot.LEGGINGS, factory.buildPacketItem(legs, actor.ownerId, actor.ownerName));
        putEquip(map, EquipmentSlot.BOOTS, factory.buildPacketItem(boots, actor.ownerId, actor.ownerName));
        ItemStack customHand = actor.services.config().main().gameplay().tools().enabled()
            ? actor.cachedCustomTool
            : null;
        if (customHand != null && !customHand.getType().isAir()) {
            putEquip(map, EquipmentSlot.MAIN_HAND, SpigotConversionUtil.fromBukkitItemStack(customHand));
        } else {
            putEquip(map, EquipmentSlot.MAIN_HAND, factory.buildPacketItem(lv.handTool(), actor.ownerId, actor.ownerName));
        }
        return map;
    }

    static void putEquip(
        EnumMap<EquipmentSlot, com.github.retrooper.packetevents.protocol.item.ItemStack> map,
        EquipmentSlot slot,
        @Nullable com.github.retrooper.packetevents.protocol.item.ItemStack item
    ) {
        if (item != null && item != com.github.retrooper.packetevents.protocol.item.ItemStack.EMPTY) {
            map.put(slot, item);
        }
    }

    EntityModelType resolveDesiredModel() {
        if (actor.skinId != null) {
            MinionSkinSpec skin = actor.services.config().skins().get(actor.skinId.toLowerCase());
            if (skin != null) {
                return skin.modelType();
            }
        }
        JobSpec job = resolveJobSpec();
        return job != null ? job.modelType() : EntityModelType.ARMOR_STAND;
    }

    @Nullable SkinSource resolveDesiredSkinSource() {
        if (actor.skinId != null) {
            MinionSkinSpec skin = actor.services.config().skins().get(actor.skinId.toLowerCase());
            if (skin != null && skin.modelType() == EntityModelType.PLAYER) {
                return skin.playerSkin();
            }
        }
        JobSpec job = resolveJobSpec();
        return job != null ? job.playerSkin() : null;
    }

    void refreshHologram(boolean skipSendIfClean) {
        if (actor.sceneNode == null) {
            return;
        }
        MainConfig.HologramSettings holoCfg = actor.services.config().main().hologram();
        actor.sceneNode.applyHologramSettings(holoCfg);
        if (!actor.settings.hologramEnabled() || !holoCfg.enabled()) {
            return;
        }
        JobSpec job = resolveJobSpec();
        JobSpec.JobLevelSpec lv = job != null ? job.levelConfig(actor.level) : null;
        int maxHunger = lv != null ? lv.maxHunger() : 100;
        int maxStorage = lv != null ? lv.maxStorage() : 64;
        String statusText = cachedStatusLabel();

        String joined = String.join("<newline>", holoCfg.lines());
        Component rendered = actor.services.config().messages().deserialize(
            joined,
            MessageBundle.unparsed("name", actor.customName),
            MessageBundle.unparsed("owner", actor.ownerName),
            MessageBundle.unparsed("job", job != null ? job.translatedName() : actor.jobId),
            MessageBundle.unparsed("actor.level", String.valueOf(actor.level)),
            MessageBundle.parsed("status", statusText),
            MessageBundle.unparsed("actor.hunger", String.valueOf(actor.hunger)),
            MessageBundle.unparsed("max_hunger", String.valueOf(maxHunger)),
            MessageBundle.unparsed("items", String.valueOf(actor.totalStoredItems())),
            MessageBundle.unparsed("max_items", String.valueOf(maxStorage)),
            MessageBundle.unparsed("stat", String.valueOf(actor.stats))
        );
        actor.sceneNode.setBaseHologramText(rendered);
        if (!skipSendIfClean) {
            actor.services.refreshHologramViewers(actor.sceneNode);
        }
    }

    String cachedStatusLabel() {
        var labels = actor.services.config().uiLabels();
        if (!actor.settings.working()) {
            return labels.statusPaused();
        }
        if (!actor.services.config().main().gameplay().disableHunger() && actor.hunger <= 0) {
            return labels.statusHungry();
        }
        return labels.statusWorking();
    }

    void flushDirtyNodePackets() {
        if (actor.sceneNode == null || !actor.sceneNode.primary().hasPendingDirty()) {
            return;
        }
        List<PacketWrapper<?>> packets = new ArrayList<>(2);
        actor.sceneNode.primary().appendDirtyPackets(packets);
        if (!packets.isEmpty()) {
            actor.services.sendNodeUpdatePackets(actor.id, packets);
        }
    }

    void publishChange(boolean refreshHolo) {
        actor.revision++;
        MinionSnapshot snap = buildSnapshot();
        actor.cachedSnapshot = snap;
        actor.services.markDirty(actor.id);
        if (refreshHolo) {
            refreshHologram(false);
        }
        if (!actor.snapshotListeners.isEmpty()) {
            for (Consumer<MinionSnapshot> listener : actor.snapshotListeners) {
                try {
                    listener.accept(snap);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    MinionSnapshot buildSnapshot() {
        JobSpec job = resolveJobSpec();
        JobSpec.JobLevelSpec lv = job != null ? job.levelConfig(actor.level) : null;
        int maxHunger = lv != null ? lv.maxHunger() : 100;
        int maxStorage = lv != null ? lv.maxStorage() : 64;
        return new MinionSnapshot(
            actor.id,
            actor.ownerId,
            actor.ownerName,
            actor.jobId,
            actor.customName,
            actor.position,
            actor.facing,
            actor.level,
            actor.stats,
            actor.exp,
            actor.hunger,
            maxHunger,
            actor.skinId,
            Set.copyOf(actor.trustedPlayers),
            actor.linkedChest,
            actor.settings,
            List.copyOf(actor.storage),
            maxStorage,
            actor.totalStoredItems(),
            actor.revision,
            actor.customToolBytes,
            actor.lastWorkAt,
            List.copyOf(actor.upgrades)
        );
    }

    @Nullable JobSpec resolveJobSpec() {
        return actor.services.config().job(actor.jobId);
    }

    void log(UUID actorId, String actorName, MinionLogType type, String detail) {
        if (!actor.services.config().main().gameplay().enableAuditLogs()) {
            return;
        }
        actor.services.appendLog(new MinionLogEntry(actor.id, actor.ownerId, actorId, actorName, type, detail, System.currentTimeMillis()));
    }

    String formatNumber(double value) {
        if (actor.services.config().main().gameplay().compactNumberFormat()) {
            return NumberFormatUtil.formatCompact(value);
        }
        return NumberFormatUtil.formatStandard(value, actor.services.config().main().gameplay().numberFormat());
    }
}
