package com.aether.minions.packet;

import com.aether.minions.api.model.EntityModelType;
import com.aether.minions.api.model.MinionFacing;
import com.aether.minions.config.MainConfig;
import com.aether.minions.config.MinionAnimationSpec;
import com.aether.minions.config.MinionDisplaySpec;
import com.aether.minions.config.MinionModelSpec;
import com.aether.minions.config.MinionPoseSpec;
import com.aether.packet.EntityIdAllocator;
import com.aether.packet.MetadataSchemaRegistry;
import com.aether.packet.PacketItemFactory;
import com.aether.packet.VirtualEntity;
import com.aether.runtime.spatial.BlockPos;
import com.github.retrooper.packetevents.protocol.attribute.Attributes;
import com.github.retrooper.packetevents.protocol.entity.pose.EntityPose;
import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.player.EquipmentSlot;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityAnimation;
import net.kyori.adventure.text.Component;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Composite pure-packet visual scene node for a stationary minion supporting 3 model architectures:
 * <ol>
 *     <li>{@code ARMOR_STAND}: 6 equipment slots (incl. off-hand), {@code scale} attribute, visibility, keyframe/wave LUT animations</li>
 *     <li>{@code PLAYER}: player profile + skin layers, {@code scale} attribute, crouch/swing animations</li>
 *     <li>{@code ITEM_DISPLAY}: 3D custom item/block display (CraftEngine), 3-axis scale/translation/rotation &amp; pulse animations</li>
 * </ol>
 * Accompanied by a native {@code TEXT_DISPLAY} hologram, scale-derived {@code INTERACTION} hitbox, and optional alert {@code ITEM_DISPLAY} badge.
 */
public final class MinionSceneNode {

    public enum VisualState {
        WORKING,
        PAUSED,
        HUNGRY,
        STORAGE_FULL
    }

    private final UUID minionId;
    private final BlockPos position;
    private final MetadataSchemaRegistry schemaRegistry;
    private final VirtualEntity hologram;
    private final VirtualEntity hitbox;
    private final VirtualEntity alertIcon;
    private final List<PacketWrapper<?>> scratchPackets = new ArrayList<>(4);

    private EntityModelType modelType;
    private volatile VirtualEntity primary;
    private MinionFacing facing;
    private double baseHologramOffsetY;
    private volatile boolean perMinionHologramEnabled;
    private volatile boolean globalHologramEnabled = true;
    private long appliedHologramRevision = -1L;

    private MinionModelSpec modelSpec = MinionModelSpec.DEFAULT;
    private MinionDisplaySpec displaySpec = MinionDisplaySpec.DEFAULT;
    private @Nullable ItemStack displayPacketItem;
    private @Nullable ItemStack appliedDisplayPacketItem;
    private byte appliedDisplayTransform = -1;
    private final float[] restDisplayQuat = new float[]{0.0f, 0.0f, 0.0f, 1.0f};
    private float[] displayQuatFrames = new float[0];
    private boolean scaleAttributeApplied;

    private Component baseHologramText = Component.empty();
    private @Nullable Component activeTalkLine;

    private MinionAnimationSpec.CompiledAnimation animation = MinionAnimationSpec.CompiledAnimation.NONE;
    private MinionPoseSpec basePose = MinionPoseSpec.DEFAULT_MINI;
    private MinionPoseSpec pausedPose = MinionPoseSpec.PAUSED_DROOP;
    private MinionPoseSpec hungryPose = MinionPoseSpec.HUNGRY_DROOP;
    private MinionPoseSpec fullPose = MinionPoseSpec.DEFAULT_MINI;
    private VisualState visualState = VisualState.WORKING;
    private boolean pausedCrouch = true;
    private boolean hungryGlow = true;
    private boolean poseReactions = true;
    private MinionPoseSpec restingBase = MinionPoseSpec.DEFAULT_MINI;
    private MinionPoseSpec restingPaused = MinionPoseSpec.PAUSED_DROOP;
    private MinionPoseSpec restingHungry = MinionPoseSpec.HUNGRY_DROOP;
    private MinionPoseSpec restingFull = MinionPoseSpec.DEFAULT_MINI;

    private boolean alertIconEnabled = true;
    private double alertIconOffsetY = 0.55;
    private @Nullable String alertIconCacheKey;
    private boolean alertIconVisible;

    public MinionSceneNode(
        UUID minionId,
        BlockPos position,
        MinionFacing facing,
        EntityModelType modelType,
        double hologramOffsetY,
        boolean hologramEnabled,
        EntityIdAllocator idAllocator,
        MetadataSchemaRegistry schemaRegistry
    ) {
        this.minionId = minionId;
        this.position = position;
        this.facing = facing;
        this.modelType = modelType != null ? modelType : EntityModelType.ARMOR_STAND;
        this.baseHologramOffsetY = hologramOffsetY;
        this.perMinionHologramEnabled = hologramEnabled;
        this.schemaRegistry = schemaRegistry;
        this.primary = createPrimary(this.modelType, idAllocator);
        this.hologram = new VirtualEntity(
            idAllocator.nextEntityId(),
            UUID.randomUUID(),
            EntityTypes.TEXT_DISPLAY,
            schemaRegistry
        );
        this.hitbox = new VirtualEntity(
            idAllocator.nextEntityId(),
            UUID.randomUUID(),
            EntityTypes.INTERACTION,
            schemaRegistry
        );
        this.alertIcon = new VirtualEntity(
            idAllocator.nextEntityId(),
            UUID.randomUUID(),
            EntityTypes.ITEM_DISPLAY,
            schemaRegistry
        );
        configureStaticMetadata();
        recomputeEffectivePoses();
        rebuildDisplayTransformCache();
        applyRestingPoseToPrimary();
    }

    private VirtualEntity createPrimary(EntityModelType type, EntityIdAllocator idAllocator) {
        EntityType peType = switch (type) {
            case PLAYER -> EntityTypes.MANNEQUIN;
            case ITEM_DISPLAY -> EntityTypes.ITEM_DISPLAY;
            case ARMOR_STAND -> EntityTypes.ARMOR_STAND;
        };
        int entityId = idAllocator.nextEntityId();
        UUID uuid = UUID.randomUUID();
        this.appliedDisplayPacketItem = null;
        this.appliedDisplayTransform = -1;
        VirtualEntity entity = type == EntityModelType.PLAYER
                ? VirtualEntity.humanoid(entityId, uuid, schemaRegistry) : new VirtualEntity(entityId, uuid, peType, schemaRegistry);
        this.scaleAttributeApplied = false;
        entity.metadata().setSilent(true);
        entity.metadata().setNoGravity(true);
        switch (type) {
            case ARMOR_STAND -> entity.metadata().setInvisible(!modelSpec.resolvedVisible());
            case PLAYER -> entity.metadata().setPlayerSkinParts(modelSpec.resolvedSkinLayers());
            case ITEM_DISPLAY -> {
                entity.metadata().setDisplayShadow(0.0f, 0.0f);
                applyDisplayRestMetadata(entity);
            }
        }
        return entity;
    }

    private void configureStaticMetadata() {
        applyHologramSettings(MainConfig.HologramSettings.DEFAULT, 0L);
        alertIcon.metadata().setDisplayShadow(0.0f, 0.0f);
        alertIcon.metadata().setDisplayBrightness(MetadataSchemaRegistry.FULL_BRIGHT_OVERRIDE);
        alertIcon.metadata().setDisplayBillboard((byte) 3);
        alertIcon.metadata().setDisplayViewRange(1.0f);
        updateHitboxDimensions();
    }

    public float computedHitboxWidth() {
        if (modelSpec.hitboxWidth() != null) {
            return modelSpec.hitboxWidth();
        }
        double scale = modelSpec.resolvedScale();
        if (modelType == EntityModelType.ITEM_DISPLAY) {
            float sx = Math.max(displaySpec.scale().x(), displaySpec.scale().z());
            return clampFloat((float) (0.85 * Math.max(0.65, sx * scale)), 0.50f, 4.0f);
        }
        return clampFloat((float) (0.85 * scale), 0.45f, 4.0f);
    }

    public float computedHitboxHeight() {
        if (modelSpec.hitboxHeight() != null) {
            return modelSpec.hitboxHeight();
        }
        double scale = modelSpec.resolvedScale();
        if (modelType == EntityModelType.ITEM_DISPLAY) {
            float h = Math.max(1.25f, displaySpec.translation().y() + displaySpec.scale().y() * (float) scale * 0.6f);
            return clampFloat(h, 0.65f, 6.0f);
        }
        float baseH;
        if (modelType == EntityModelType.PLAYER) {
            baseH = (visualState == VisualState.PAUSED && pausedCrouch) ? 1.65f : 1.95f;
        } else {
            baseH = effectiveRestingPose().small() ? 1.25f : 1.95f;
        }
        return clampFloat((float) (baseH * scale), 0.45f, 6.0f);
    }

    public double effectiveHologramOffsetY() {
        if (modelSpec.hologramOffsetY() != null) {
            return modelSpec.hologramOffsetY();
        }
        double scale = modelSpec.resolvedScale();
        if (modelType == EntityModelType.ITEM_DISPLAY) {
            double top = displaySpec.translation().y() + displaySpec.scale().y() * scale * 0.75 + 0.55;
            return Math.max(1.35, Math.min(8.0, top));
        }
        double baseBody = (modelType == EntityModelType.PLAYER || !effectiveRestingPose().small()) ? 1.80 : 1.05;
        double adjusted = baseHologramOffsetY + (scale - 1.0) * baseBody;
        return Math.max(0.75, Math.min(8.0, adjusted));
    }

    private double eyeOffsetY() {
        double scale = modelSpec.resolvedScale();
        if (modelType == EntityModelType.ITEM_DISPLAY) {
            return Math.max(0.4, displaySpec.translation().y() + 0.25);
        }
        if (modelType == EntityModelType.PLAYER) {
            return 1.62 * scale;
        }
        return (effectiveRestingPose().small() ? 0.90 : 1.60) * scale;
    }

    private void updateHitboxDimensions() {
        hitbox.metadata().setInteractionSize(computedHitboxWidth(), computedHitboxHeight(), true);
    }

    public UUID minionId() { return minionId; }
    public BlockPos position() { return position; }
    public MinionFacing facing() { return facing; }
    public EntityModelType modelType() { return modelType; }
    public MinionModelSpec modelSpec() { return modelSpec; }
    public VirtualEntity primary() { return primary; }
    public VirtualEntity hologram() { return hologram; }
    public VirtualEntity hitbox() { return hitbox; }
    public VirtualEntity alertIcon() { return alertIcon; }
    public MinionAnimationSpec.CompiledAnimation animation() { return animation; }
    public int animationDurationTicks() { return animation.durationTicks(); }

    public boolean isHologramEnabled() {
        return perMinionHologramEnabled && globalHologramEnabled;
    }

    public boolean isAlertIconVisible() {
        return alertIconVisible && alertIconEnabled && isHologramEnabled();
    }

    public int[] clickableEntityIds() {
        return new int[]{primary.entityId(), hitbox.entityId()};
    }

    public int[] allEntityIds() {
        return new int[]{primary.entityId(), hologram.entityId(), hitbox.entityId(), alertIcon.entityId()};
    }

    public void applyHologramSettings(MainConfig.HologramSettings holoCfg, long configRevision) {
        if (configRevision == appliedHologramRevision) {
            return;
        }
        appliedHologramRevision = configRevision;
        this.globalHologramEnabled = holoCfg.enabled();
        this.baseHologramOffsetY = holoCfg.offsetY();
        MainConfig.HologramStyle style = holoCfg.style();

        float scale = (float) style.textScale();
        hologram.metadata().setDisplayScale(scale, scale, scale);
        hologram.metadata().setDisplayBillboard(style.billboard().packetOrdinal());
        hologram.metadata().setDisplayViewRange((float) style.viewRange());
        hologram.metadata().setDisplayShadow(0.0f, 0.0f);
        hologram.metadata().setDisplayBrightness(style.fullBright() ? MetadataSchemaRegistry.FULL_BRIGHT_OVERRIDE : -1);

        int bgArgb = holoCfg.backgroundArgb();
        hologram.metadata().setTextDisplayStyle(
            holoCfg.lineWidth(),
            bgArgb,
            style.opacityByte(),
            style.textShadow(),
            style.seeThrough(),
            style.defaultBackground(),
            style.alignment().flagMask()
        );

        this.alertIconEnabled = style.alertIconEnabled();
        this.alertIconOffsetY = style.alertIconOffsetY();
        float iconScale = (float) style.alertIconScale();
        alertIcon.metadata().setDisplayScale(iconScale, iconScale, iconScale);
        alertIcon.metadata().setDisplayViewRange((float) style.viewRange());
    }

    public void configurePoseAndAnimation(
        MinionAnimationSpec.CompiledAnimation compiledAnimation,
        @Nullable MinionPoseSpec poseSpec,
        MainConfig.VisualSettings visuals,
        MinionPoseSpec resolvedPausedPose,
        MinionPoseSpec resolvedHungryPose,
        MinionPoseSpec resolvedFullPose
    ) {
        this.animation = compiledAnimation != null ? compiledAnimation : MinionAnimationSpec.CompiledAnimation.NONE;
        this.basePose = poseSpec != null ? poseSpec : MinionPoseSpec.DEFAULT_MINI;
        if (visuals != null) {
            this.pausedCrouch = visuals.pausedCrouch();
            this.hungryGlow = visuals.hungryGlow();
            this.poseReactions = visuals.poseReactions();
        }
        this.pausedPose = resolvedPausedPose != null ? resolvedPausedPose : MinionPoseSpec.PAUSED_DROOP;
        this.hungryPose = resolvedHungryPose != null ? resolvedHungryPose : MinionPoseSpec.HUNGRY_DROOP;
        this.fullPose = resolvedFullPose != null ? resolvedFullPose : MinionPoseSpec.DEFAULT_MINI;
        recomputeEffectivePoses();
        rebuildDisplayTransformCache();
        applyRestingPoseToPrimary();
        updateHitboxDimensions();
    }

    public void applyModelParameters(
        MinionModelSpec spec,
        @Nullable ItemStack displayItemPacket
    ) {
        this.modelSpec = spec != null ? spec : MinionModelSpec.DEFAULT;
        this.displaySpec = this.modelSpec.display() != null ? this.modelSpec.display() : MinionDisplaySpec.DEFAULT;
        this.displayPacketItem = displayItemPacket;

        double scale = this.modelSpec.resolvedScale();
        switch (modelType) {
            case ARMOR_STAND -> {
                primary.metadata().setInvisible(!this.modelSpec.resolvedVisible());
                if (Math.abs(scale - 1.0) > 1e-4 || scaleAttributeApplied) {
                    primary.setAttribute(Attributes.SCALE, scale);
                    scaleAttributeApplied = true;
                }
            }
            case PLAYER -> {
                primary.metadata().setPlayerSkinParts(this.modelSpec.resolvedSkinLayers());
                if (Math.abs(scale - 1.0) > 1e-4 || scaleAttributeApplied) {
                    primary.setAttribute(Attributes.SCALE, scale);
                    scaleAttributeApplied = true;
                }
            }
            case ITEM_DISPLAY -> {
                rebuildDisplayTransformCache();
                applyDisplayRestMetadata(primary);
            }
        }
        updateHitboxDimensions();
    }

    private void applyDisplayRestMetadata(VirtualEntity target) {
        float mul = (float) modelSpec.resolvedScale();
        MinionPoseSpec.Vec3 sc = displaySpec.scale();
        MinionPoseSpec.Vec3 tr = displaySpec.translation();
        MinionPoseSpec.Vec3 rot = displaySpec.rotation();

        var metadata = target.metadata();
        metadata.setDisplayScale(sc.x() * mul, sc.y() * mul, sc.z() * mul);
        metadata.setDisplayTranslation(tr.x(), tr.y(), tr.z());
        if (modelType == EntityModelType.ITEM_DISPLAY) {
            metadata.setDisplayLeftRotation(restDisplayQuat[0], restDisplayQuat[1], restDisplayQuat[2], restDisplayQuat[3]);
        } else {
            metadata.setDisplayLeftRotationEulerDeg(rot.x(), rot.y(), rot.z());
        }
        metadata.setDisplayBillboard(displaySpec.billboard().packetOrdinal());
        metadata.setDisplayInterpolation(0, displaySpec.interpolationDuration(), 0);
        metadata.setDisplayViewRange(displaySpec.viewRange());
        metadata.setDisplayBrightness(displaySpec.fullBright() ? MetadataSchemaRegistry.FULL_BRIGHT_OVERRIDE : -1);
        if (displayPacketItem != null) {
            byte transformOrd = displaySpec.transformOrdinal();
            if (target != primary || appliedDisplayPacketItem != displayPacketItem || appliedDisplayTransform != transformOrd) {
                target.metadata().setDisplayItem(displayPacketItem, transformOrd);
                if (target == primary) {
                    appliedDisplayPacketItem = displayPacketItem;
                    appliedDisplayTransform = transformOrd;
                }
            }
        }
    }

    private void rebuildDisplayTransformCache() {
        MinionPoseSpec.Vec3 rot = displaySpec.rotation();
        Quaternionf rest = new Quaternionf().rotationYXZ(
            (float) Math.toRadians(rot.y()),
            (float) Math.toRadians(rot.x()),
            (float) Math.toRadians(rot.z())
        );
        restDisplayQuat[0] = rest.x;
        restDisplayQuat[1] = rest.y;
        restDisplayQuat[2] = rest.z;
        restDisplayQuat[3] = rest.w;

        float[] frames = animation.displayFrames();
        int frameCount = frames.length / MinionAnimationSpec.CompiledAnimation.DISPLAY_STRIDE;
        if (frameCount <= 0) {
            displayQuatFrames = new float[0];
            return;
        }
        if (displayQuatFrames.length != frameCount * 4) {
            displayQuatFrames = new float[frameCount * 4];
        }
        for (int f = 0; f < frameCount; f++) {
            int base = f * MinionAnimationSpec.CompiledAnimation.DISPLAY_STRIDE;
            float pitch = rot.x() + frames[base + 5];
            float yaw = rot.y() + frames[base + 4];
            float roll = rot.z();
            Quaternionf q = new Quaternionf().rotationYXZ(
                (float) Math.toRadians(yaw),
                (float) Math.toRadians(pitch),
                (float) Math.toRadians(roll)
            );
            int qBase = f * 4;
            displayQuatFrames[qBase] = q.x;
            displayQuatFrames[qBase + 1] = q.y;
            displayQuatFrames[qBase + 2] = q.z;
            displayQuatFrames[qBase + 3] = q.w;
        }
    }

    public boolean updateVisualAndAlertState(
        VisualState nextState,
        MainConfig.HologramSettings holoCfg,
        @Nullable PacketItemFactory itemFactory
    ) {
        boolean stateChanged = this.visualState != nextState;
        this.visualState = nextState;

        boolean crouch = (nextState == VisualState.PAUSED) && pausedCrouch;
        boolean glow = (nextState == VisualState.HUNGRY) && hungryGlow;

        if (modelType == EntityModelType.PLAYER) {
            boolean c = crouch || effectiveRestingPose().crouching();
            primary.metadata().setCrouching(c);
            primary.metadata().setPose(c ? EntityPose.CROUCHING : EntityPose.STANDING);
        } else if (modelType == EntityModelType.ARMOR_STAND && poseReactions && stateChanged) {
            applyRestingPoseToPrimary();
        }
        primary.metadata().setGlowing(glow);

        MainConfig.HologramStyle style = holoCfg.style();
        this.alertIconEnabled = style.alertIconEnabled();
        this.alertIconOffsetY = style.alertIconOffsetY();

        com.aether.item.GuiItemSpec alertSpec = null;
        if (alertIconEnabled && itemFactory != null && nextState != VisualState.WORKING) {
            alertSpec = style.resolveAlertItemSpec(nextState.name());
        }

        boolean wasVisible = alertIconVisible;
        if (alertSpec != null) {
            byte transformOrd = style.alertTransformOrdinal();
            String cacheKey = nextState.name() + "|" + alertSpec.material() + "|"
                + alertSpec.customModelFloats() + "|" + alertSpec.customModelFlags() + "|"
                + alertSpec.customModelStrings() + "|" + alertSpec.customModelColors() + "|" + alertSpec.itemModel() + "|" + transformOrd;
            if (!Objects.equals(this.alertIconCacheKey, cacheKey)) {
                this.alertIconCacheKey = cacheKey;
                ItemStack peItem = itemFactory.toPacket(alertSpec, null, null);
                alertIcon.metadata().setDisplayItem(peItem, transformOrd);
            }
            this.alertIconVisible = true;
        } else {
            this.alertIconCacheKey = null;
            this.alertIconVisible = false;
        }
        return wasVisible != alertIconVisible;
    }

    private void recomputeEffectivePoses() {
        this.restingBase = basePose;
        this.restingPaused = pausedPose.withSmall(basePose.small());
        this.restingHungry = hungryPose.withSmall(basePose.small());
        this.restingFull = fullPose.withSmall(basePose.small());
    }

    private MinionPoseSpec effectiveRestingPose() {
        if (!poseReactions) {
            return restingBase;
        }
        return switch (visualState) {
            case PAUSED -> restingPaused;
            case HUNGRY -> restingHungry;
            case STORAGE_FULL -> restingFull;
            default -> restingBase;
        };
    }

    private void applyRestingPoseToPrimary() {
        if (modelType == EntityModelType.ITEM_DISPLAY) {
            applyDisplayRestMetadata(primary);
            return;
        }
        MinionPoseSpec p = effectiveRestingPose();
        if (modelType == EntityModelType.ARMOR_STAND) {
            primary.metadata().setArmorStandFlags(p.small(), p.arms(), !p.basePlate(), false);
            primary.metadata().setArmorStandHeadRotation(p.head().x(), p.head().y(), p.head().z());
            primary.metadata().setArmorStandBodyRotation(p.body().x(), p.body().y(), p.body().z());
            primary.metadata().setArmorStandLeftArmRotation(p.leftArm().x(), p.leftArm().y(), p.leftArm().z());
            primary.metadata().setArmorStandRightArmRotation(p.rightArm().x(), p.rightArm().y(), p.rightArm().z());
            primary.metadata().setArmorStandLeftLegRotation(p.leftLeg().x(), p.leftLeg().y(), p.leftLeg().z());
            primary.metadata().setArmorStandRightLegRotation(p.rightLeg().x(), p.rightLeg().y(), p.rightLeg().z());
        } else {
            boolean crouch = p.crouching() || (visualState == VisualState.PAUSED && pausedCrouch);
            primary.metadata().setCrouching(crouch);
            primary.metadata().setPose(crouch ? EntityPose.CROUCHING : EntityPose.STANDING);
        }
    }

    public boolean replaceModelIfNeeded(
        MinionModelSpec nextSpec,
        @Nullable UserProfile profile,
        EnumMap<EquipmentSlot, ItemStack> equipment,
        @Nullable ItemStack displayItemPacket,
        EntityIdAllocator idAllocator
    ) {
        MinionModelSpec resolved = nextSpec != null ? nextSpec : MinionModelSpec.DEFAULT;
        EntityModelType nextType = resolved.resolvedType();
        if (nextType == this.modelType) {
            if (nextType == EntityModelType.PLAYER && profile != null) {
                primary.setPlayerProfile(profile);
            }
            if (nextType != EntityModelType.ITEM_DISPLAY) {
                primary.setEquipmentMap(equipment);
            }
            applyModelParameters(resolved, displayItemPacket);
            applyRestingPoseToPrimary();
            return false;
        }
        this.modelSpec = resolved;
        this.displaySpec = resolved.display() != null ? resolved.display() : MinionDisplaySpec.DEFAULT;
        this.displayPacketItem = displayItemPacket;
        this.modelType = nextType;
        this.primary = createPrimary(nextType, idAllocator);
        if (nextType == EntityModelType.PLAYER && profile != null) {
            this.primary.setPlayerProfile(profile);
        }
        if (nextType != EntityModelType.ITEM_DISPLAY) {
            this.primary.setEquipmentMap(equipment);
        }
        applyModelParameters(resolved, displayItemPacket);
        applyRestingPoseToPrimary();
        return true;
    }

    public void setFacing(MinionFacing facing) { this.facing = facing; }
    public void setHologramEnabled(boolean enabled) { this.perMinionHologramEnabled = enabled; }
    public void setHologramOffsetY(double offsetY) { this.baseHologramOffsetY = offsetY; }

    public void setBaseHologramText(Component text) {
        if (Objects.equals(this.baseHologramText, text)) return;
        this.baseHologramText = text;
        refreshCombinedHologramText();
    }

    public void setTalkOverlay(@Nullable Component talkLine) {
        if (Objects.equals(this.activeTalkLine, talkLine)) return;
        this.activeTalkLine = talkLine;
        refreshCombinedHologramText();
    }

    private void refreshCombinedHologramText() {
        if (activeTalkLine == null) {
            hologram.metadata().clearOverlays();
            hologram.metadata().setTextDisplayText(baseHologramText);
            return;
        }
        Component combined = Component.empty()
            .append(activeTalkLine)
            .appendNewline()
            .append(baseHologramText);
        hologram.metadata().beginOverlay();
        hologram.metadata().setTextDisplayText(combined);
        hologram.metadata().endOverlay();
    }

    public static float[] computeLookYawPitch(BlockPos origin, BlockPos target, double eyeOffsetY) {
        double dx = target.centerX() - origin.centerX();
        double eyeY = origin.y() + eyeOffsetY;
        double dy = (target.y() + 0.5) - eyeY;
        double dz = target.centerZ() - origin.centerZ();
        double horiz = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float pitch = horiz < 1e-4 ? 0.0f : (float) Math.toDegrees(-Math.atan2(dy, horiz));
        pitch = Math.max(-75.0f, Math.min(75.0f, pitch));
        return new float[]{yaw, pitch};
    }

    public List<PacketWrapper<?>> buildLookAtPackets(BlockPos target) {
        scratchPackets.clear();
        appendLookAtPackets(target, scratchPackets);
        return scratchPackets.isEmpty() ? List.of() : scratchPackets;
    }

    public boolean appendLookAtPackets(BlockPos target, List<PacketWrapper<?>> out) {
        if (modelType == EntityModelType.ITEM_DISPLAY && displaySpec.billboard() != MainConfig.BillboardMode.FIXED) {
            return false;
        }
        float[] yawPitch = computeLookYawPitch(position, target, eyeOffsetY());
        float yaw = yawPitch[0];
        float pitch = yawPitch[1];

        if (modelType == EntityModelType.ARMOR_STAND) {
            MinionPoseSpec rest = effectiveRestingPose();
            primary.metadata().setArmorStandHeadRotation(
                clampFloat(rest.head().x() + pitch * 0.75f, -65f, 65f),
                rest.head().y(),
                rest.head().z()
            );
        }
        int before = out.size();
        primary.appendRotationPackets(yaw, pitch, out);
        primary.appendDirtyPackets(out);
        return out.size() > before;
    }

    public List<PacketWrapper<?>> buildResetFacingPackets() {
        scratchPackets.clear();
        appendResetFacingPackets(scratchPackets);
        return scratchPackets.isEmpty() ? List.of() : scratchPackets;
    }

    public boolean appendResetFacingPackets(List<PacketWrapper<?>> out) {
        if (modelType == EntityModelType.ITEM_DISPLAY && displaySpec.billboard() != MainConfig.BillboardMode.FIXED) {
            return false;
        }
        if (modelType == EntityModelType.ARMOR_STAND) {
            MinionPoseSpec rest = effectiveRestingPose();
            primary.metadata().setArmorStandHeadRotation(rest.head().x(), rest.head().y(), rest.head().z());
        }
        int before = out.size();
        primary.appendRotationPackets(facing.yaw(), 0.0f, out);
        primary.appendDirtyPackets(out);
        return out.size() > before;
    }

    /**
     * Advances declarative precompiled LUT animation at {@code stepIndex} (0 = reset to rest).
     * Skips non-keyframe ticks automatically for reduced packet bandwidth.
     */
    public @Nullable PacketWrapper<?> applyArmAnimationStep(int stepIndex) {
        if (animation.isNone()) {
            return null;
        }
        if (stepIndex <= 0) {
            applyRestingPoseToPrimary();
            return null;
        }

        if (modelType == EntityModelType.PLAYER) {
            boolean wantCrouch = animation.isPlayerCrouchingAt(stepIndex)
                || effectiveRestingPose().crouching()
                || (visualState == VisualState.PAUSED && pausedCrouch);
            primary.metadata().setCrouching(wantCrouch);
            primary.metadata().setPose(wantCrouch ? EntityPose.CROUCHING : EntityPose.STANDING);

            if (animation.playerSwingMainStep() > 0 && stepIndex == animation.playerSwingMainStep()) {
                return new WrapperPlayServerEntityAnimation(
                    primary.entityId(),
                    WrapperPlayServerEntityAnimation.EntityAnimationType.SWING_MAIN_ARM
                );
            }
            if (animation.playerSwingOffStep() > 0 && stepIndex == animation.playerSwingOffStep()) {
                return new WrapperPlayServerEntityAnimation(
                    primary.entityId(),
                    WrapperPlayServerEntityAnimation.EntityAnimationType.SWING_OFF_HAND
                );
            }
            return null;
        }

        if (!animation.isActiveFrameTick(stepIndex)) {
            return null;
        }
        int frameIdx = animation.frameIndexForTick(stepIndex);

        if (modelType == EntityModelType.ITEM_DISPLAY) {
            float[] dFrames = animation.displayFrames();
            int base = frameIdx * MinionAnimationSpec.CompiledAnimation.DISPLAY_STRIDE;
            if (base + 5 >= dFrames.length) return null;
            float mul = (float) modelSpec.resolvedScale();
            MinionPoseSpec.Vec3 sc = displaySpec.scale();
            MinionPoseSpec.Vec3 tr = displaySpec.translation();
            MinionPoseSpec.Vec3 rot = displaySpec.rotation();

            primary.metadata().setDisplayInterpolation(0, Math.max(1, animation.frameStepTicks()), 0);
            primary.metadata().setDisplayScale(
                Math.max(0.05f, (sc.x() + dFrames[base]) * mul),
                Math.max(0.05f, (sc.y() + dFrames[base + 1]) * mul),
                Math.max(0.05f, (sc.z() + dFrames[base + 2]) * mul)
            );
            primary.metadata().setDisplayTranslation(tr.x(), tr.y() + dFrames[base + 3], tr.z());
            int qBase = frameIdx * 4;
            if (qBase + 3 < displayQuatFrames.length) {
                primary.metadata().setDisplayLeftRotation(
                    displayQuatFrames[qBase],
                    displayQuatFrames[qBase + 1],
                    displayQuatFrames[qBase + 2],
                    displayQuatFrames[qBase + 3]
                );
            } else {
                primary.metadata().setDisplayLeftRotationEulerDeg(rot.x() + dFrames[base + 5], rot.y() + dFrames[base + 4], rot.z());
            }
            return null;
        }

        // ARMOR_STAND: zero-allocation precompiled LUT read; only joints with an active track are written
        float[] jFrames = animation.jointFrames();
        int base = frameIdx * MinionAnimationSpec.CompiledAnimation.JOINT_STRIDE;
        if (base + 17 >= jFrames.length) return null;
        MinionPoseSpec rest = effectiveRestingPose();
        int jointMask = animation.jointMask();
        if ((jointMask & 1) != 0) {
            primary.metadata().setArmorStandHeadRotation(
                rest.head().x() + jFrames[base],
                rest.head().y() + jFrames[base + 1],
                rest.head().z() + jFrames[base + 2]
            );
        }
        if ((jointMask & (1 << 1)) != 0) {
            primary.metadata().setArmorStandBodyRotation(
                rest.body().x() + jFrames[base + 3],
                rest.body().y() + jFrames[base + 4],
                rest.body().z() + jFrames[base + 5]
            );
        }
        if ((jointMask & (1 << 2)) != 0) {
            primary.metadata().setArmorStandLeftArmRotation(
                rest.leftArm().x() + jFrames[base + 6],
                rest.leftArm().y() + jFrames[base + 7],
                rest.leftArm().z() + jFrames[base + 8]
            );
        }
        if ((jointMask & (1 << 3)) != 0) {
            primary.metadata().setArmorStandRightArmRotation(
                rest.rightArm().x() + jFrames[base + 9],
                rest.rightArm().y() + jFrames[base + 10],
                rest.rightArm().z() + jFrames[base + 11]
            );
        }
        if ((jointMask & (1 << 4)) != 0) {
            primary.metadata().setArmorStandLeftLegRotation(
                rest.leftLeg().x() + jFrames[base + 12],
                rest.leftLeg().y() + jFrames[base + 13],
                rest.leftLeg().z() + jFrames[base + 14]
            );
        }
        if ((jointMask & (1 << 5)) != 0) {
            primary.metadata().setArmorStandRightLegRotation(
                rest.rightLeg().x() + jFrames[base + 15],
                rest.rightLeg().y() + jFrames[base + 16],
                rest.rightLeg().z() + jFrames[base + 17]
            );
        }
        return null;
    }

    public List<PacketWrapper<?>> buildPrimarySpawnPackets() {
        List<PacketWrapper<?>> list = new ArrayList<>(8);
        primary.appendSpawnPackets(
            position.centerX(),
            position.y(),
            position.centerZ(),
            facing.yaw(),
            0.0f,
            list
        );
        hitbox.appendSpawnPackets(
            position.centerX(),
            position.y(),
            position.centerZ(),
            0.0f,
            0.0f,
            list
        );
        return list;
    }

    public List<PacketWrapper<?>> buildHologramSpawnPackets() {
        double holoY = position.y() + effectiveHologramOffsetY();
        List<PacketWrapper<?>> list = new ArrayList<>(4);
        hologram.appendSpawnPackets(position.centerX(), holoY, position.centerZ(), 0.0f, 0.0f, list);
        if (isAlertIconVisible()) {
            alertIcon.appendSpawnPackets(position.centerX(), holoY + alertIconOffsetY, position.centerZ(), 0.0f, 0.0f, list);
        }
        return list;
    }

    public List<PacketWrapper<?>> buildAlertIconSpawnPackets() {
        double holoY = position.y() + effectiveHologramOffsetY();
        List<PacketWrapper<?>> list = new ArrayList<>(2);
        alertIcon.appendSpawnPackets(position.centerX(), holoY + alertIconOffsetY, position.centerZ(), 0.0f, 0.0f, list);
        return list;
    }

    public PacketWrapper<?> buildDestroyPrimaryAndHitboxPacket(int primaryEntityId) {
        return new WrapperPlayServerDestroyEntities(primaryEntityId, hitbox.entityId());
    }

    public PacketWrapper<?> buildDestroyAllPacket() {
        return new WrapperPlayServerDestroyEntities(
            primary.entityId(),
            hologram.entityId(),
            hitbox.entityId(),
            alertIcon.entityId()
        );
    }

    public PacketWrapper<?> buildDestroyHologramPacket() {
        return new WrapperPlayServerDestroyEntities(hologram.entityId(), alertIcon.entityId());
    }

    public PacketWrapper<?> buildDestroyAlertIconPacket() {
        return alertIcon.buildDestroyPacket();
    }

    private static float clampFloat(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }
}
