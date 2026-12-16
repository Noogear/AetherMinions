package com.aether.minions.actor;

import com.aether.config.paper.MessageBundle;
import com.aether.hook.skin.SkinService;
import com.aether.hook.skin.SkinSource;
import com.aether.item.GuiItemSpec;
import com.aether.minions.api.model.EntityModelType;
import com.aether.minions.api.model.MinionLogEntry;
import com.aether.minions.api.model.MinionLogType;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.config.CosmeticsConfig;
import com.aether.minions.config.JobSpec;
import com.aether.minions.config.MainConfig;
import com.aether.minions.config.MinionAnimationSpec;
import com.aether.minions.config.MinionDisplaySpec;
import com.aether.minions.config.MinionModelSpec;
import com.aether.minions.config.MinionPoseSpec;
import com.aether.minions.config.PluginConfig;
import com.aether.minions.packet.MinionSceneNode;
import com.aether.minions.storage.MinionStorage;
import com.aether.packet.PacketInteractionRouter;
import com.aether.packet.PacketItemFactory;
import com.aether.text.placeholder.CompiledPlaceholderTemplate;
import com.aether.text.placeholder.ExternalPlaceholderBackend;
import com.aether.text.placeholder.PlaceholderEvalScope;
import com.github.retrooper.packetevents.protocol.player.EquipmentSlot;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Scene appearance, level evolution, skin/display resolution, equipment, hologram, and snapshot
 * controller for {@link MinionActor}.
 */
final class MinionVisualController {

    private final MinionActor actor;
    private final List<PacketWrapper<?>> flushScratch = new ArrayList<>(4);

    private long compiledHoloRev = -1L;
    private CompiledPlaceholderTemplate compiledHoloTemplate = CompiledPlaceholderTemplate.EMPTY;
    private boolean hologramDirty = true;
    private volatile @Nullable OfflinePlayer cachedOwner;
    private volatile @Nullable String[] lastExternalValues;
    private volatile @Nullable String lastLocalFingerprint;
    private final AtomicBoolean extEvalInFlight = new AtomicBoolean(false);

    MinionVisualController(MinionActor actor) {
        this.actor = actor;
    }

    /** Resolved appearance combining level evolution stage + optional skin override. */
    record ResolvedAppearance(
        MinionModelSpec model,
        JobSpec.ArmorSpec armor,
        JobSpec.ParticleSpec particle,
        MinionPoseSpec restingPose,
        MinionAnimationSpec.CompiledAnimation animation
    ) {
    }

    ResolvedAppearance resolveEffectiveAppearance() {
        PluginConfig cfg = actor.services.config();
        JobSpec job = resolveJobSpec();
        JobSpec.JobLevelSpec lv = job != null ? job.levelConfig(actor.level) : null;
        JobSpec.LevelAppearanceStage stage = lv != null
            ? lv.appearance()
            : new JobSpec.LevelAppearanceStage(MinionModelSpec.DEFAULT, JobSpec.ArmorSpec.EMPTY, JobSpec.ParticleSpec.DEFAULT, false);

        MinionModelSpec model = stage.model();
        JobSpec.ArmorSpec armor = stage.armor();
        JobSpec.ParticleSpec particle = stage.particle();

        CosmeticsConfig.SkinEntry skin = actor.skinId != null
            ? cfg.skinEntries().get(actor.skinId.toLowerCase(Locale.ROOT))
            : null;
        if (skin != null) {
            double levelScale = model.resolvedScale();
            if (skin.model() != null) {
                model = model.mergeWith(skin.model());
                if (skin.inheritLevelScale()) {
                    model = model.withScale(levelScale);
                }
            }
            if (skin.armor() != null) {
                CosmeticsConfig.ArmorOverride ov = skin.armor();
                armor = armor.mergeWith(new JobSpec.ArmorSpec(
                    ov.helmet(), ov.chestplate(), ov.leggings(), ov.boots(), ov.offHand()
                ));
            }
        }

        MinionPoseSpec restingPose = model.inlinePose() != null
            ? model.inlinePose()
            : cfg.resolvePose(model.poseId(), MinionPoseSpec.DEFAULT_MINI);
        String animId = model.animationId() != null
            ? model.animationId()
            : (job != null ? job.resolvedAnimationId() : "swing");
        MinionAnimationSpec.CompiledAnimation compiledAnim = cfg.compiledAnimation(animId);

        return new ResolvedAppearance(model, armor, particle, restingPose, compiledAnim);
    }

    void applyVisualStateInitial() {
        if (actor.sceneNode == null) {
            return;
        }
        PluginConfig cfg = actor.services.config();
        MainConfig main = cfg.main();
        ResolvedAppearance app = resolveEffectiveAppearance();

        actor.sceneNode.applyHologramSettings(main.hologram(), cfg.revision());
        configureNodePoses(cfg, main, app);

        com.github.retrooper.packetevents.protocol.item.ItemStack displayPacket = buildDisplayPacketItem(app.model());
        EnumMap<EquipmentSlot, com.github.retrooper.packetevents.protocol.item.ItemStack> eq =
            app.model().resolvedType() == EntityModelType.ITEM_DISPLAY ? new EnumMap<>(EquipmentSlot.class) : buildEquipmentPacketMap(app.armor());

        if (actor.entityIdAllocator != null && app.model().resolvedType() != actor.sceneNode.modelType()) {
            actor.sceneNode.replaceModelIfNeeded(app.model(), null, eq, displayPacket, actor.entityIdAllocator);
        } else {
            actor.sceneNode.applyModelParameters(app.model(), displayPacket);
            if (app.model().resolvedType() != EntityModelType.ITEM_DISPLAY) {
                actor.sceneNode.primary().setEquipmentMap(eq);
            }
        }
        syncVisualAndAlertState(main, resolveLevelSpec());
        hologramDirty = true;
        resolvePlayerSkinAsyncIfNeeded(app.model().resolvedType(), app.model().playerSkin());
    }

    void resolveAndApplySceneAppearance() {
        if (actor.sceneNode == null || actor.entityIdAllocator == null) {
            return;
        }
        PluginConfig cfg = actor.services.config();
        MainConfig main = cfg.main();
        ResolvedAppearance app = resolveEffectiveAppearance();

        actor.sceneNode.applyHologramSettings(main.hologram(), cfg.revision());
        configureNodePoses(cfg, main, app);

        EntityModelType nextType = app.model().resolvedType();
        SkinSource skinSource = app.model().playerSkin();
        com.github.retrooper.packetevents.protocol.item.ItemStack displayPacket = buildDisplayPacketItem(app.model());
        EnumMap<EquipmentSlot, com.github.retrooper.packetevents.protocol.item.ItemStack> eq =
            nextType == EntityModelType.ITEM_DISPLAY ? new EnumMap<>(EquipmentSlot.class) : buildEquipmentPacketMap(app.armor());

        UserProfile profile = nextType == EntityModelType.PLAYER && actor.services.skinService() != null
            ? com.aether.packet.PacketItemFactory.buildUserProfile(
                actor.sceneNode.primary().uuid(),
                actor.services.skinService().resolveInstant(skinSource, actor.ownerId, actor.ownerName)
            )
            : null;

        int oldPrimaryId = actor.sceneNode.primary().entityId();
        boolean swapped = actor.sceneNode.replaceModelIfNeeded(app.model(), profile, eq, displayPacket, actor.entityIdAllocator);
        if (swapped) {
            PacketInteractionRouter<UUID> router = actor.services.interactionRouter();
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

    private void configureNodePoses(PluginConfig cfg, MainConfig main, ResolvedAppearance app) {
        MainConfig.VisualSettings vis = main.gameplay().visuals();
        actor.sceneNode.configurePoseAndAnimation(
            app.animation(),
            app.restingPose(),
            vis,
            cfg.resolvePose(vis.pausedPoseId(), MinionPoseSpec.PAUSED_DROOP),
            cfg.resolvePose(vis.hungryPoseId(), MinionPoseSpec.HUNGRY_DROOP),
            cfg.resolvePose(vis.fullPoseId(), MinionPoseSpec.DEFAULT_MINI)
        );
    }

    private @Nullable com.github.retrooper.packetevents.protocol.item.ItemStack buildDisplayPacketItem(MinionModelSpec model) {
        if (model.resolvedType() != EntityModelType.ITEM_DISPLAY) {
            return null;
        }
        PacketItemFactory factory = actor.services.itemFactory();
        if (factory == null) {
            return null;
        }
        MinionDisplaySpec disp = model.display() != null ? model.display() : MinionDisplaySpec.DEFAULT;
        GuiItemSpec itemSpec = disp.displayItem() != null ? disp.displayItem() : GuiItemSpec.simple("AMETHYST_CLUSTER");
        return factory.toPacket(itemSpec, actor.ownerId, actor.ownerName);
    }

    void syncVisualAndAlertState(MainConfig main, @Nullable JobSpec.JobLevelSpec lv) {
        if (actor.sceneNode == null) {
            return;
        }
        boolean alertToggled = updateVisualStateOnly(main, lv);
        flushDirtyNodePackets();
        if (alertToggled) {
            actor.services.syncAlertIconToggle(actor.sceneNode);
        } else if (actor.sceneNode.isAlertIconVisible()) {
            actor.services.refreshHologramViewers(actor.sceneNode);
        }
    }

    private boolean updateVisualStateOnly(MainConfig main, @Nullable JobSpec.JobLevelSpec lv) {
        MinionSceneNode.VisualState nextState;
        if (!actor.settings.working() || actor.recoveryRequired()) {
            nextState = MinionSceneNode.VisualState.PAUSED;
        } else if (!main.gameplay().disableHunger() && actor.hunger <= 0) {
            nextState = MinionSceneNode.VisualState.HUNGRY;
        } else if (lv != null
            && actor.strategy.requiresAvailableStorage()
            && !lv.autoSell()
            && !actor.hasAutoSellFlag()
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
        return alertToggled;
    }

    @Nullable JobSpec.JobLevelSpec resolveLevelSpec() {
        JobSpec job = resolveJobSpec();
        return job != null ? job.levelConfig(actor.level) : null;
    }

    @Nullable MinionPoseSpec resolveRestingPose() {
        return resolveEffectiveAppearance().restingPose();
    }

    @Nullable SkinSource resolveDesiredSkinSource() {
        return resolveEffectiveAppearance().model().playerSkin();
    }

    void resolvePlayerSkinAsyncIfNeeded(EntityModelType modelType, @Nullable SkinSource source) {
        if (modelType != EntityModelType.PLAYER || source == null || actor.services.skinService() == null || actor.sceneNode == null) {
            return;
        }
        SkinService.ResolvedSkin instant = actor.services.skinService().resolveInstant(source, actor.ownerId, actor.ownerName);
        if (instant != null) {
            actor.sceneNode.primary().setPlayerProfile(com.aether.packet.PacketItemFactory.buildUserProfile(actor.sceneNode.primary().uuid(), instant));
            return;
        }
        actor.services.skinService().resolveAsync(source, actor.ownerId, actor.ownerName).thenAccept(opt -> {
            if (opt.isEmpty()) return;
            actor.shard.execute(() -> {
                if (actor.sceneNode.modelType() != EntityModelType.PLAYER) return;
                int oldId = actor.sceneNode.primary().entityId();
                UserProfile resolvedProfile = com.aether.packet.PacketItemFactory.buildUserProfile(actor.sceneNode.primary().uuid(), opt.get());
                actor.sceneNode.primary().setPlayerProfile(resolvedProfile);
                actor.services.syncModelReplacement(actor.sceneNode, oldId, actor.shard);
            });
        });
    }

    void applyEquipmentToSceneNode() {
        if (actor.sceneNode == null || actor.sceneNode.modelType() == EntityModelType.ITEM_DISPLAY) {
            return;
        }
        ResolvedAppearance app = resolveEffectiveAppearance();
        actor.sceneNode.primary().setEquipmentMap(buildEquipmentPacketMap(app.armor()));
        flushDirtyNodePackets();
    }

    EnumMap<EquipmentSlot, com.github.retrooper.packetevents.protocol.item.ItemStack> buildEquipmentPacketMap(JobSpec.ArmorSpec armor) {
        EnumMap<EquipmentSlot, com.github.retrooper.packetevents.protocol.item.ItemStack> map = new EnumMap<>(EquipmentSlot.class);
        PacketItemFactory factory = actor.services.itemFactory();
        JobSpec job = resolveJobSpec();
        if (factory == null || job == null) {
            return map;
        }
        JobSpec.JobLevelSpec lv = job.levelConfig(actor.level);

        putEquip(map, EquipmentSlot.HELMET, factory.toPacket(armor.helmet(), actor.ownerId, actor.ownerName));
        putEquip(map, EquipmentSlot.CHEST_PLATE, factory.toPacket(armor.chestplate(), actor.ownerId, actor.ownerName));
        putEquip(map, EquipmentSlot.LEGGINGS, factory.toPacket(armor.leggings(), actor.ownerId, actor.ownerName));
        putEquip(map, EquipmentSlot.BOOTS, factory.toPacket(armor.boots(), actor.ownerId, actor.ownerName));
        putEquip(map, EquipmentSlot.OFF_HAND, factory.toPacket(armor.offHand(), actor.ownerId, actor.ownerName));

        ItemStack customHand = actor.services.config().main().gameplay().tools().enabled()
            ? actor.cachedCustomTool
            : null;
        if (customHand != null && !customHand.getType().isAir()) {
            putEquip(map, EquipmentSlot.MAIN_HAND, SpigotConversionUtil.fromBukkitItemStack(customHand));
        } else {
            putEquip(map, EquipmentSlot.MAIN_HAND, factory.toPacket(lv.handTool(), actor.ownerId, actor.ownerName));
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

    void refreshHologram(boolean skipSendIfClean) {
        refreshHologramInternal(skipSendIfClean, true);
    }

    void onHologramViewerEnter() {
        if (!hologramDirty || actor.sceneNode == null) {
            return;
        }
        // Update the node's base hologram state without broadcasting a separate metadata packet;
        // the first viewer's spawn bundle carries the fresh metadata in the correct order.
        refreshHologramInternal(false, false);
    }

    private void refreshHologramInternal(boolean skipSendIfClean, boolean sendViewers) {
        if (actor.sceneNode == null) {
            return;
        }
        var cfg = actor.services.config();
        MainConfig.HologramSettings holoCfg = cfg.main().hologram();
        actor.sceneNode.applyHologramSettings(holoCfg, cfg.revision());
        if (!actor.settings.hologramEnabled() || !holoCfg.enabled()) {
            hologramDirty = false;
            return;
        }
        if (!actor.services.hasHologramViewers(actor.id)) {
            hologramDirty = true;
            return;
        }
        ensureHoloTemplateCompiled(cfg, holoCfg);
        CompiledPlaceholderTemplate tpl = this.compiledHoloTemplate;
        ExternalPlaceholderBackend extBackend = cfg.messages().externalPlaceholderBackend();
        boolean hasExternal = !tpl.isStatic() && extBackend != null && extBackend.isAvailable();

        String localFingerprint = buildLocalFingerprint(cfg);
        boolean localChanged = !localFingerprint.equals(this.lastLocalFingerprint);

        if (!hasExternal) {
            if (!localChanged && skipSendIfClean) return;
            if (localChanged || !skipSendIfClean) {
                renderHologramOnShard(cfg, tpl, null, null, localFingerprint, sendViewers);
            }
            return;
        }

        if (localChanged) {
            renderHologramOnShard(cfg, tpl, extBackend, this.lastExternalValues, localFingerprint, sendViewers);
        }

        if (Bukkit.getServer() == null || !actor.services.hasHologramViewers(actor.id)) {
            return;
        }
        var dispatcher = actor.services.regionDispatcher();
        if (dispatcher == null || !extEvalInFlight.compareAndSet(false, true)) {
            return;
        }
        boolean submitted = dispatcher.submitChunkTask(actor.position, () -> {
            try {
                PlaceholderEvalScope.run(() -> {
                    OfflinePlayer owner = resolveOwnerCached();
                    String[] nextVals = tpl.evaluateTokenValues(extBackend, owner, null);
                    boolean unchanged = this.lastExternalValues != null
                        && CompiledPlaceholderTemplate.valuesEqual(this.lastExternalValues, nextVals);
                    if (unchanged && !localChanged) return;
                    this.lastExternalValues = nextVals;
                    actor.shard().execute(() -> {
                        if (actor.sceneNode == null || !actor.settings.hologramEnabled()) return;
                        String curFingerprint = buildLocalFingerprint(actor.services.config());
                        renderHologramOnShard(actor.services.config(), tpl, extBackend, nextVals, curFingerprint, true);
                    });
                });
            } finally {
                extEvalInFlight.set(false);
            }
        });
        if (!submitted) {
            extEvalInFlight.set(false);
        }
    }

    private void ensureHoloTemplateCompiled(PluginConfig cfg, MainConfig.HologramSettings holoCfg) {
        long rev = cfg.revision();
        if (this.compiledHoloRev == rev) return;
        String joined = String.join("<newline>", holoCfg.lines());
        this.compiledHoloTemplate = CompiledPlaceholderTemplate.compile(
            MessageBundle.normalizePlaceholders(joined, net.kyori.adventure.text.minimessage.tag.resolver.TagResolver.empty())
        );
        this.compiledHoloRev = rev;
        this.lastLocalFingerprint = null;
        this.lastExternalValues = null;
    }

    private @Nullable OfflinePlayer resolveOwnerCached() {
        Player online = Bukkit.getPlayer(actor.ownerId);
        if (online != null) return online;
        OfflinePlayer cached = this.cachedOwner;
        if (cached != null) return cached;
        var identityCache = actor.services.playerIdentityCache();
        String cachedName = identityCache != null
            ? identityCache.findName(actor.ownerId).orElse(actor.ownerName)
            : actor.ownerName;
        if (cachedName != null && !cachedName.isBlank()) {
            OfflinePlayer byName = Bukkit.getOfflinePlayerIfCached(cachedName);
            if (byName != null && actor.ownerId.equals(byName.getUniqueId())) {
                this.cachedOwner = byName;
                return byName;
            }
        }
        return null;
    }

    private String buildLocalFingerprint(PluginConfig cfg) {
        return cfg.revision() + "|" + actor.customName + "|" + actor.jobId + "|" + actor.level
            + "|" + cachedStatusLabel() + "|" + actor.hunger + "|" + actor.totalStoredItems()
            + "|" + actor.effectiveMaxStorage() + "|" + actor.stats;
    }

    private void renderHologramOnShard(
        PluginConfig cfg,
        CompiledPlaceholderTemplate tpl,
        @Nullable ExternalPlaceholderBackend extBackend,
        @Nullable String[] preEvaluatedExtVals,
        String localFingerprint,
        boolean sendViewers
    ) {
        JobSpec job = resolveJobSpec();
        JobSpec.JobLevelSpec lv = job != null ? job.levelConfig(actor.level) : null;
        int maxHunger = lv != null ? lv.maxHunger() : 100;
        int maxStorage = actor.effectiveMaxStorage();
        String statusText = cachedStatusLabel();

        net.kyori.adventure.text.minimessage.tag.resolver.TagResolver localResolver =
            net.kyori.adventure.text.minimessage.tag.resolver.TagResolver.resolver(
                MessageBundle.unparsed("name", actor.customName),
                MessageBundle.unparsed("owner", actor.ownerName),
                MessageBundle.unparsed("job", job != null ? job.translatedName() : actor.jobId),
                MessageBundle.unparsed("level", String.valueOf(actor.level)),
                MessageBundle.parsed("status", statusText),
                MessageBundle.unparsed("hunger", String.valueOf(actor.hunger)),
                MessageBundle.unparsed("max_hunger", String.valueOf(maxHunger)),
                MessageBundle.unparsed("items", String.valueOf(actor.totalStoredItems())),
                MessageBundle.unparsed("items_formatted", cfg.formatCompactLong(actor.totalStoredItems())),
                MessageBundle.unparsed("max_items", String.valueOf(maxStorage)),
                MessageBundle.unparsed("max_items_formatted", cfg.formatCompactLong(maxStorage)),
                MessageBundle.unparsed("stat", String.valueOf(actor.stats)),
                MessageBundle.unparsed("stat_formatted", cfg.formatCompactLong(actor.stats))
            );

        Component rendered;
        if (extBackend != null && preEvaluatedExtVals != null && !tpl.isStatic()) {
            rendered = tpl.renderComponentFromValues(
                preEvaluatedExtVals,
                extBackend,
                null,
                null,
                net.kyori.adventure.text.minimessage.MiniMessage.miniMessage(),
                localResolver
            );
        } else {
            rendered = cfg.messages().deserialize(tpl.raw(), localResolver);
        }
        this.lastLocalFingerprint = localFingerprint;
        this.hologramDirty = false;
        actor.sceneNode.setBaseHologramText(rendered);
        if (sendViewers) {
            actor.services.refreshHologramViewers(actor.sceneNode);
        }
    }

    String cachedStatusLabel() {
        var msgs = actor.services.config().messages();
        if (!actor.reviewEscrow.isEmpty()) return msgs.raw("ui-labels.status-review-locked");
        if (actor.recoveryRequired()) return msgs.raw("ui-labels.status-recovery-locked");
        if (actor.saleStatusKey() != null) return msgs.raw(actor.saleStatusKey());
        if (!actor.settings.working()) return msgs.raw("ui-labels.status-paused");
        if (!actor.services.config().main().gameplay().disableHunger() && actor.hunger <= 0) {
            return msgs.raw("ui-labels.status-hungry");
        }
        return msgs.raw("ui-labels.status-working");
    }

    void beginNodePacketBatch() {
        flushScratch.clear();
    }

    List<PacketWrapper<?>> nodePacketBatch() {
        return flushScratch;
    }

    void appendDirtyPrimaryPackets() {
        if (actor.sceneNode != null && actor.sceneNode.primary().hasPendingDirty()) {
            actor.sceneNode.primary().appendDirtyPackets(flushScratch);
        }
    }

    void flushNodePacketBatch() {
        if (!flushScratch.isEmpty()) {
            actor.services.sendNodeUpdatePackets(actor.id, flushScratch);
            flushScratch.clear();
        }
    }

    void flushDirtyNodePackets() {
        if (actor.sceneNode == null || !actor.sceneNode.primary().hasPendingDirty()) {
            return;
        }
        flushScratch.clear();
        appendDirtyPrimaryPackets();
        flushNodePacketBatch();
    }

    boolean commitWorkCycle(
        boolean changed,
        int dirtyBits,
        @Nullable com.aether.runtime.spatial.BlockPos focusPoint,
        MainConfig main,
        @Nullable JobSpec.JobLevelSpec lv
    ) {
        if (actor.sceneNode == null) {
            if (changed) {
                commitSnapshotWithoutVisual(dirtyBits);
                notifySnapshotListeners();
            }
            return false;
        }
        flushScratch.clear();
        boolean lookSent = focusPoint != null && actor.sceneNode.appendLookAtPackets(focusPoint, flushScratch);
        boolean alertToggled = false;
        if (changed) {
            alertToggled = commitSnapshot(main, lv, dirtyBits);
            refreshHologramInternal(true, false);
        }
        appendDirtyPrimaryPackets();
        flushNodePacketBatch();
        if (changed) {
            if (alertToggled) {
                actor.services.syncAlertIconToggle(actor.sceneNode);
            }
            actor.services.refreshHologramViewers(actor.sceneNode);
            notifySnapshotListeners();
        }
        return lookSent;
    }

    private boolean commitSnapshot(MainConfig main, @Nullable JobSpec.JobLevelSpec lv, int dirtyBits) {
        commitSnapshotWithoutVisual(dirtyBits);
        return updateVisualStateOnly(main, lv);
    }

    private void commitSnapshotWithoutVisual(int dirtyBits) {
        actor.revision++;
        MinionSnapshot snap = buildSnapshot();
        actor.cachedSnapshot = snap;
        int mask = actor.pendingDirtyMask | dirtyBits;
        actor.pendingDirtyMask = 0;
        if (mask == 0) mask = MinionStorage.DIRTY_CORE;
        actor.services.markDirty(actor.id, mask);
    }

    private void notifySnapshotListeners() {
        if (actor.snapshotListeners.isEmpty()) {
            return;
        }
        MinionSnapshot snap = actor.cachedSnapshot;
        for (Consumer<MinionSnapshot> listener : actor.snapshotListeners) {
            try {
                listener.accept(snap);
            } catch (Throwable ignored) {
            }
        }
    }

    void publishChange(boolean refreshHolo, int dirtyBits) {
        actor.pendingDirtyMask |= (dirtyBits == 0 ? MinionStorage.DIRTY_CORE : dirtyBits);
        if (actor.batchMutationDepth > 0) {
            actor.pendingSnapshotDirty = true;
            if (refreshHolo) actor.pendingHoloDirty = true;
            return;
        }
        commitChangeNow(refreshHolo);
    }

    void flushPendingMutations() {
        if (!actor.pendingSnapshotDirty && !actor.pendingHoloDirty) {
            return;
        }
        boolean holo = actor.pendingHoloDirty;
        actor.pendingSnapshotDirty = false;
        actor.pendingHoloDirty = false;
        commitChangeNow(holo);
    }

    private void commitChangeNow(boolean refreshHolo) {
        actor.revision++;
        MinionSnapshot snap = buildSnapshot();
        actor.cachedSnapshot = snap;
        actor.services.markDirty(actor.id, actor.consumePendingDirtyMask());
        if (refreshHolo) {
            refreshHologram(true);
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
        int maxStorage = actor.effectiveMaxStorage();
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
            java.util.Set.copyOf(actor.trustedPlayers),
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
        if (!actor.services.config().main().gameplay().enableAuditLogs()) return;
        actor.services.appendLog(new MinionLogEntry(actor.id, actor.ownerId, actorId, actorName, type, detail, System.currentTimeMillis()));
    }

    String formatNumber(double value) {
        return actor.services.config().formatMoney(value);
    }
}
