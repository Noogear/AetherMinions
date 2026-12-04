package com.aether.minions.packet;

import com.aether.common.math.FastTrig;
import com.aether.config.paper.PaperCodecs;
import com.aether.packet.VirtualEntity;

import com.aether.packet.MetadataSchemaRegistry;

import com.aether.packet.EntityIdAllocator;

import com.aether.runtime.spatial.BlockPos;
import com.aether.minions.api.model.EntityModelType;
import com.aether.minions.api.model.MinionFacing;
import com.aether.packet.PacketItemFactory;
import com.aether.minions.config.MainConfig;
import com.aether.minions.config.MinionCodecs;
import com.aether.minions.config.MinionPoseSpec;
import com.github.retrooper.packetevents.protocol.entity.pose.EntityPose;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.player.EquipmentSlot;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityAnimation;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Composite pure-packet visual scene node for a stationary minion:
 * <ol>
 *     <li>Primary visual entity ({@code ARMOR_STAND} or {@code PLAYER})</li>
 *     <li>Native {@code TEXT_DISPLAY} hologram with temporary talk bubble overlay and full-bright style</li>
 *     <li>{@code INTERACTION} hitbox for accurate click targeting</li>
 *     <li>Optional alert {@code ITEM_DISPLAY} badge when paused, hungry, or full</li>
 * </ol>
 */
public final class MinionSceneNode {

    public enum VisualState {
        WORKING,
        PAUSED,
        HUNGRY,
        STORAGE_FULL
    }

    private static final byte ALL_SKIN_LAYERS = 0x7F;
    public static final int ANIMATION_TOTAL_STEPS = 16;

    private final UUID minionId;
    private final BlockPos position;
    private final MetadataSchemaRegistry schemaRegistry;
    private final VirtualEntity hologram;
    private final VirtualEntity hitbox;
    private final VirtualEntity alertIcon;

    private EntityModelType modelType;
    private VirtualEntity primary;
    private MinionFacing facing;
    private double hologramOffsetY;
    private boolean perMinionHologramEnabled;
    private boolean globalHologramEnabled = true;

    private Component baseHologramText = Component.empty();
    private @Nullable Component activeTalkLine;

    private AnimationStyle animationStyle = AnimationStyle.SWING;
    private MinionPoseSpec basePose = MinionPoseSpec.DEFAULT_MINI;
    private MinionPoseSpec pausedPose = MinionPoseSpec.PAUSED_DROOP;
    private MinionPoseSpec hungryPose = MinionPoseSpec.HUNGRY_DROOP;
    private MinionPoseSpec fullPose = MinionPoseSpec.DEFAULT_MINI;
    private VisualState visualState = VisualState.WORKING;
    private boolean pausedCrouch = true;
    private boolean hungryGlow = true;
    private boolean poseReactions = true;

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
        this.modelType = modelType;
        this.hologramOffsetY = hologramOffsetY;
        this.perMinionHologramEnabled = hologramEnabled;
        this.schemaRegistry = schemaRegistry;
        this.primary = createPrimary(modelType, idAllocator);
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
        applyRestingPoseToPrimary();
    }

    private VirtualEntity createPrimary(EntityModelType type, EntityIdAllocator idAllocator) {
        VirtualEntity entity = new VirtualEntity(
            idAllocator.nextEntityId(),
            UUID.randomUUID(),
            type == EntityModelType.PLAYER ? EntityTypes.PLAYER : EntityTypes.ARMOR_STAND,
            schemaRegistry
        );
        entity.metadata().setSilent(true);
        entity.metadata().setNoGravity(true);
        if (type == EntityModelType.ARMOR_STAND) {
            entity.metadata().setInvisible(false);
        } else {
            entity.metadata().setPlayerSkinParts(ALL_SKIN_LAYERS);
        }
        return entity;
    }

    private void configureStaticMetadata() {
        applyHologramSettings(MainConfig.HologramSettings.DEFAULT);
        alertIcon.metadata().setDisplayShadow(0.0f, 0.0f);
        alertIcon.metadata().setDisplayBrightness(MetadataSchemaRegistry.FULL_BRIGHT_OVERRIDE);
        alertIcon.metadata().setDisplayBillboard((byte) 3);
        alertIcon.metadata().setDisplayViewRange(1.0f);
        updateHitboxDimensions();
    }

    private void updateHitboxDimensions() {
        float width = 0.85f;
        float height;
        if (modelType == EntityModelType.PLAYER) {
            height = (visualState == VisualState.PAUSED && pausedCrouch) ? 1.65f : 1.95f;
        } else {
            height = effectiveRestingPose().small() ? 1.25f : 1.95f;
        }
        hitbox.metadata().setInteractionSize(width, height, true);
    }

    public UUID minionId() {
        return minionId;
    }

    public BlockPos position() {
        return position;
    }

    public MinionFacing facing() {
        return facing;
    }

    public EntityModelType modelType() {
        return modelType;
    }

    public VirtualEntity primary() {
        return primary;
    }

    public VirtualEntity hologram() {
        return hologram;
    }

    public VirtualEntity hitbox() {
        return hitbox;
    }

    public VirtualEntity alertIcon() {
        return alertIcon;
    }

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

    public void applyHologramSettings(MainConfig.HologramSettings holoCfg) {
        this.globalHologramEnabled = holoCfg.enabled();
        this.hologramOffsetY = holoCfg.offsetY();
        MainConfig.HologramStyle style = holoCfg.style();

        float scale = (float) style.textScale();
        hologram.metadata().setDisplayScale(scale, scale, scale);
        hologram.metadata().setDisplayBillboard(style.billboard().packetOrdinal());
        hologram.metadata().setDisplayViewRange((float) style.viewRange());
        hologram.metadata().setDisplayShadow(0.0f, 0.0f);
        if (style.fullBright()) {
            hologram.metadata().setDisplayBrightness(MetadataSchemaRegistry.FULL_BRIGHT_OVERRIDE);
        } else {
            hologram.metadata().setDisplayBrightness(-1);
        }

        int bgArgb = PaperCodecs.decodeArgbColor(holoCfg.backgroundColor(), PaperCodecs.DEFAULT_BACKGROUND_COLOR);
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

    public void configurePoseAndStyle(
        AnimationStyle style,
        @Nullable MinionPoseSpec poseSpec,
        MainConfig.VisualSettings visuals
    ) {
        this.animationStyle = style != null ? style : AnimationStyle.SWING;
        this.basePose = poseSpec != null ? poseSpec : MinionPoseSpec.DEFAULT_MINI;
        if (visuals != null) {
            this.pausedCrouch = visuals.pausedCrouch();
            this.hungryGlow = visuals.hungryGlow();
            this.poseReactions = visuals.poseReactions();
            this.pausedPose = visuals.pausedPose();
            this.hungryPose = visuals.hungryPose();
            this.fullPose = visuals.fullPose();
        }
        applyRestingPoseToPrimary();
        updateHitboxDimensions();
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
            primary.metadata().setCrouching(crouch || effectiveRestingPose().crouching());
            primary.metadata().setPose((crouch || effectiveRestingPose().crouching()) ? EntityPose.CROUCHING : EntityPose.STANDING);
        } else if (poseReactions && stateChanged) {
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
                + alertSpec.customModelData() + "|" + alertSpec.itemModel() + "|" + transformOrd;
            if (!Objects.equals(this.alertIconCacheKey, cacheKey)) {
                this.alertIconCacheKey = cacheKey;
                ItemStack peItem = itemFactory.toPacket(alertSpec, null, null);
                alertIcon.metadata().setItemDisplay(peItem, transformOrd);
            }
            this.alertIconVisible = true;
        } else {
            this.alertIconCacheKey = null;
            this.alertIconVisible = false;
        }
        return wasVisible != alertIconVisible;
    }

    private MinionPoseSpec effectiveRestingPose() {
        if (!poseReactions) {
            return basePose;
        }
        return switch (visualState) {
            case PAUSED -> pausedPose.withSmall(basePose.small());
            case HUNGRY -> hungryPose.withSmall(basePose.small());
            case STORAGE_FULL -> fullPose.withSmall(basePose.small());
            default -> basePose;
        };
    }

    private void applyRestingPoseToPrimary() {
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
        EntityModelType nextType,
        @Nullable UserProfile profile,
        EnumMap<EquipmentSlot, ItemStack> equipment,
        EntityIdAllocator idAllocator
    ) {
        if (nextType == this.modelType) {
            if (nextType == EntityModelType.PLAYER && profile != null) {
                primary.setPlayerProfile(profile);
            }
            primary.setEquipmentMap(equipment);
            applyRestingPoseToPrimary();
            updateHitboxDimensions();
            return false;
        }
        this.modelType = nextType;
        this.primary = createPrimary(nextType, idAllocator);
        if (nextType == EntityModelType.PLAYER && profile != null) {
            this.primary.setPlayerProfile(profile);
        }
        this.primary.setEquipmentMap(equipment);
        applyRestingPoseToPrimary();
        updateHitboxDimensions();
        return true;
    }

    public void setFacing(MinionFacing facing) {
        this.facing = facing;
    }

    public void setHologramEnabled(boolean enabled) {
        this.perMinionHologramEnabled = enabled;
    }

    public void setHologramOffsetY(double offsetY) {
        this.hologramOffsetY = offsetY;
    }

    public void setBaseHologramText(Component text) {
        if (Objects.equals(this.baseHologramText, text)) {
            return;
        }
        this.baseHologramText = text;
        refreshCombinedHologramText();
    }

    public void setTalkOverlay(@Nullable Component talkLine) {
        if (Objects.equals(this.activeTalkLine, talkLine)) {
            return;
        }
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

    /**
     * Computes look rotation packets aiming the virtual entity (and ArmorStand head pitch)
     * directly toward {@code target}.
     */
    public List<PacketWrapper<?>> buildLookAtPackets(BlockPos target) {
        double eyeOffset = modelType == EntityModelType.PLAYER ? 1.62 : 0.90;
        float[] yawPitch = computeLookYawPitch(position, target, eyeOffset);
        float yaw = yawPitch[0];
        float pitch = yawPitch[1];

        if (modelType == EntityModelType.ARMOR_STAND) {
            MinionPoseSpec rest = effectiveRestingPose();
            primary.metadata().setArmorStandHeadRotation(
                clampAngle(rest.head().x() + pitch * 0.75f, -65f, 65f),
                rest.head().y(),
                rest.head().z()
            );
        }
        List<PacketWrapper<?>> packets = new ArrayList<>(3);
        primary.appendRotationPackets(yaw, pitch, packets);
        primary.appendDirtyPackets(packets);
        return packets;
    }

    public List<PacketWrapper<?>> buildResetFacingPackets() {
        if (modelType == EntityModelType.ARMOR_STAND) {
            MinionPoseSpec rest = effectiveRestingPose();
            primary.metadata().setArmorStandHeadRotation(rest.head().x(), rest.head().y(), rest.head().z());
        }
        List<PacketWrapper<?>> packets = new ArrayList<>(3);
        primary.appendRotationPackets(facing.yaw(), 0.0f, packets);
        primary.appendDirtyPackets(packets);
        return packets;
    }

    public @Nullable PacketWrapper<?> applyArmAnimationStep(int stepIndex) {
        if (animationStyle == AnimationStyle.NONE) {
            return null;
        }
        if (stepIndex <= 0) {
            if (modelType == EntityModelType.ARMOR_STAND) {
                applyRestingPoseToPrimary();
            } else {
                boolean restCrouch = effectiveRestingPose().crouching() || (visualState == VisualState.PAUSED && pausedCrouch);
                primary.metadata().setCrouching(restCrouch);
                primary.metadata().setPose(restCrouch ? EntityPose.CROUCHING : EntityPose.STANDING);
            }
            return null;
        }

        float phase = (float) stepIndex / (float) ANIMATION_TOTAL_STEPS;
        float wave = (float) FastTrig.sin(phase * Math.PI);
        float doubleWave = (float) FastTrig.sin(phase * Math.PI * 2.0);

        if (modelType == EntityModelType.PLAYER) {
            if (animationStyle == AnimationStyle.HARVEST && (stepIndex == 3 || stepIndex == 4)) {
                primary.metadata().setCrouching(true);
                primary.metadata().setPose(EntityPose.CROUCHING);
            } else if (animationStyle == AnimationStyle.HARVEST && stepIndex >= 7) {
                boolean restCrouch = effectiveRestingPose().crouching() || (visualState == VisualState.PAUSED && pausedCrouch);
                primary.metadata().setCrouching(restCrouch);
                primary.metadata().setPose(restCrouch ? EntityPose.CROUCHING : EntityPose.STANDING);
            }
            if (stepIndex == 1 || (animationStyle == AnimationStyle.HARVEST && stepIndex == 8)) {
                return new WrapperPlayServerEntityAnimation(
                    primary.entityId(),
                    WrapperPlayServerEntityAnimation.EntityAnimationType.SWING_MAIN_ARM
                );
            }
            if (animationStyle == AnimationStyle.FEED && stepIndex == 6) {
                return new WrapperPlayServerEntityAnimation(
                    primary.entityId(),
                    WrapperPlayServerEntityAnimation.EntityAnimationType.SWING_OFF_HAND
                );
            }
            return null;
        }

        MinionPoseSpec rest = effectiveRestingPose();
        switch (animationStyle) {
            case CHOP -> {
                primary.metadata().setArmorStandRightArmRotation(
                    rest.rightArm().x() - 95.0f * wave,
                    rest.rightArm().y() + 28.0f * doubleWave,
                    rest.rightArm().z() + 14.0f * wave
                );
                primary.metadata().setArmorStandLeftArmRotation(
                    rest.leftArm().x() - 25.0f * wave,
                    rest.leftArm().y() - 12.0f * doubleWave,
                    rest.leftArm().z()
                );
                primary.metadata().setArmorStandBodyRotation(rest.body().x() + 10.0f * wave, 12.0f * doubleWave, rest.body().z());
                primary.metadata().setArmorStandHeadRotation(rest.head().x() + 8.0f * wave, rest.head().y(), rest.head().z());
            }
            case CAST -> {
                float castPitch = stepIndex <= 6 ? -115.0f * (stepIndex / 6.0f) : -45.0f + 12.0f * doubleWave;
                primary.metadata().setArmorStandRightArmRotation(rest.rightArm().x() + castPitch, rest.rightArm().y(), rest.rightArm().z());
                primary.metadata().setArmorStandBodyRotation(rest.body().x() - 6.0f * doubleWave, rest.body().y(), rest.body().z());
            }
            case HARVEST -> {
                primary.metadata().setArmorStandRightArmRotation(rest.rightArm().x() - 75.0f * wave, rest.rightArm().y() - 14.0f * wave, rest.rightArm().z());
                primary.metadata().setArmorStandLeftArmRotation(rest.leftArm().x() - 65.0f * wave, rest.leftArm().y() + 14.0f * wave, rest.leftArm().z());
                primary.metadata().setArmorStandBodyRotation(rest.body().x() + 16.0f * wave, rest.body().y(), rest.body().z());
                primary.metadata().setArmorStandHeadRotation(rest.head().x() + 18.0f * wave, rest.head().y(), rest.head().z());
            }
            case FEED -> {
                primary.metadata().setArmorStandRightArmRotation(rest.rightArm().x() - 65.0f * wave, rest.rightArm().y() - 18.0f * wave, rest.rightArm().z() - 8.0f * wave);
                primary.metadata().setArmorStandLeftArmRotation(rest.leftArm().x() - 65.0f * wave, rest.leftArm().y() + 18.0f * wave, rest.leftArm().z() + 8.0f * wave);
                primary.metadata().setArmorStandHeadRotation(rest.head().x() - 6.0f * wave, 10.0f * doubleWave, rest.head().z());
            }
            case INSPECT -> {
                primary.metadata().setArmorStandRightArmRotation(rest.rightArm().x() - 42.0f * wave, rest.rightArm().y(), rest.rightArm().z());
                primary.metadata().setArmorStandHeadRotation(rest.head().x() + 12.0f * wave, 14.0f * doubleWave, rest.head().z());
            }
            default -> {
                primary.metadata().setArmorStandRightArmRotation(
                    rest.rightArm().x() - 92.0f * wave,
                    rest.rightArm().y(),
                    rest.rightArm().z()
                );
                primary.metadata().setArmorStandLeftArmRotation(
                    rest.leftArm().x() + 18.0f * wave,
                    rest.leftArm().y(),
                    rest.leftArm().z()
                );
                primary.metadata().setArmorStandBodyRotation(rest.body().x() + 9.0f * wave, rest.body().y(), rest.body().z());
                primary.metadata().setArmorStandHeadRotation(rest.head().x() + 10.0f * wave, rest.head().y(), rest.head().z());
            }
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
        List<PacketWrapper<?>> list = new ArrayList<>(4);
        hologram.appendSpawnPackets(
            position.centerX(),
            position.y() + hologramOffsetY,
            position.centerZ(),
            0.0f,
            0.0f,
            list
        );
        if (isAlertIconVisible()) {
            alertIcon.appendSpawnPackets(
                position.centerX(),
                position.y() + hologramOffsetY + alertIconOffsetY,
                position.centerZ(),
                0.0f,
                0.0f,
                list
            );
        }
        return list;
    }

    public List<PacketWrapper<?>> buildAlertIconSpawnPackets() {
        List<PacketWrapper<?>> list = new ArrayList<>(2);
        alertIcon.appendSpawnPackets(
            position.centerX(),
            position.y() + hologramOffsetY + alertIconOffsetY,
            position.centerZ(),
            0.0f,
            0.0f,
            list
        );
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

    private static float clampAngle(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }
}
