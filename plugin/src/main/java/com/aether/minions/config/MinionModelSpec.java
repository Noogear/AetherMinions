package com.aether.minions.config;

import com.aether.config.view.ConfigSection;
import com.aether.hook.skin.SkinSource;
import com.aether.minions.api.model.EntityModelType;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * Unified declarative appearance model specification supporting {@code ARMOR_STAND},
 * {@code PLAYER}, and {@code ITEM_DISPLAY} with scale, visibility, hitbox/hologram overrides,
 * pose references, and custom keyframe animation references.
 */
public record MinionModelSpec(
    @Nullable EntityModelType type,
    @Nullable Double scale,
    @Nullable Boolean visible,
    @Nullable SkinSource playerSkin,
    @Nullable Byte skinLayers,
    @Nullable String poseId,
    @Nullable MinionPoseSpec inlinePose,
    @Nullable String animationId,
    @Nullable Boolean idleHeadLook,
    @Nullable MinionDisplaySpec display,
    @Nullable Float hitboxWidth,
    @Nullable Float hitboxHeight,
    @Nullable Double hologramOffsetY
) {

    public static final byte ALL_SKIN_LAYERS = 0x7F;

    public static final MinionModelSpec DEFAULT = new MinionModelSpec(
        EntityModelType.ARMOR_STAND,
        1.0,
        true,
        SkinSource.MIRROR,
        ALL_SKIN_LAYERS,
        "mini_default",
        null,
        null,
        null,
        null,
        null,
        null,
        null
    );

    public EntityModelType resolvedType() {
        return type != null ? type : EntityModelType.ARMOR_STAND;
    }

    public double resolvedScale() {
        if (scale == null || !Double.isFinite(scale) || scale <= 0.0) {
            return 1.0;
        }
        return Math.max(0.15, Math.min(6.0, scale));
    }

    public boolean resolvedVisible() {
        return visible == null || visible;
    }

    public byte resolvedSkinLayers() {
        return skinLayers != null ? skinLayers : ALL_SKIN_LAYERS;
    }

    /** Merges non-null fields from {@code overlay} on top of {@code this}. */
    public MinionModelSpec mergeWith(@Nullable MinionModelSpec overlay) {
        if (overlay == null) {
            return this;
        }
        MinionDisplaySpec mergedDisplay = overlay.display != null
            ? overlay.display.mergeOver(this.display)
            : this.display;
        return new MinionModelSpec(
            overlay.type != null ? overlay.type : this.type,
            overlay.scale != null ? overlay.scale : this.scale,
            overlay.visible != null ? overlay.visible : this.visible,
            overlay.playerSkin != null ? overlay.playerSkin : this.playerSkin,
            overlay.skinLayers != null ? overlay.skinLayers : this.skinLayers,
            overlay.poseId != null ? overlay.poseId : (overlay.inlinePose != null ? null : this.poseId),
            overlay.inlinePose != null ? overlay.inlinePose : (overlay.poseId != null ? null : this.inlinePose),
            overlay.animationId != null ? overlay.animationId : this.animationId,
            overlay.idleHeadLook != null ? overlay.idleHeadLook : this.idleHeadLook,
            mergedDisplay,
            overlay.hitboxWidth != null ? overlay.hitboxWidth : this.hitboxWidth,
            overlay.hitboxHeight != null ? overlay.hitboxHeight : this.hitboxHeight,
            overlay.hologramOffsetY != null ? overlay.hologramOffsetY : this.hologramOffsetY
        );
    }

    public MinionModelSpec withScale(double nextScale) {
        return new MinionModelSpec(
            type, nextScale, visible, playerSkin, skinLayers,
            poseId, inlinePose, animationId, idleHeadLook, display,
            hitboxWidth, hitboxHeight, hologramOffsetY
        );
    }

    public static @Nullable MinionModelSpec parseOptional(@Nullable ConfigSection sec) {
        if (sec == null || sec.isEmpty()) {
            return null;
        }
        EntityModelType type = null;
        if (sec.has("type")) {
            type = parseModelType(sec.getString("type", null));
        } else if (sec.has("model-type")) {
            type = parseModelType(sec.getString("model-type", null));
        }
        Double scale = sec.has("scale") ? Math.max(0.15, Math.min(6.0, sec.getDouble("scale", 1.0))) : null;
        Boolean visible = sec.has("visible") ? sec.getBoolean("visible", true) : null;
        SkinSource skin = sec.has("player-skin") ? SkinSource.parse(sec.getString("player-skin", null)) : null;
        Byte skinLayers = sec.has("skin-layers") ? (byte) sec.getInt("skin-layers", ALL_SKIN_LAYERS) : null;

        String poseId = null;
        MinionPoseSpec inlinePose = null;
        if (sec.has("pose")) {
            if (sec.isSection("pose")) {
                inlinePose = MinionPoseSpec.parseOptional(sec.section("pose"));
            } else {
                String rawPose = sec.getString("pose", null);
                if (rawPose != null && !rawPose.isBlank()) {
                    poseId = rawPose.trim().toLowerCase(Locale.ROOT);
                }
            }
        }
        String animationId = null;
        if (sec.has("animation")) {
            String rawAnim = sec.getString("animation", null);
            if (rawAnim != null && !rawAnim.isBlank()) {
                animationId = rawAnim.trim().toLowerCase(Locale.ROOT);
            }
        } else if (sec.has("animation-style")) {
            String rawAnim = sec.getString("animation-style", null);
            if (rawAnim != null && !rawAnim.isBlank()) {
                animationId = rawAnim.trim().toLowerCase(Locale.ROOT);
            }
        }
        Boolean idleHeadLook = sec.has("idle-head-look") ? sec.getBoolean("idle-head-look", true) : null;
        MinionDisplaySpec display = sec.has("display") ? MinionDisplaySpec.parseOptional(sec.section("display")) : null;

        Float hitboxW = null;
        Float hitboxH = null;
        if (sec.has("hitbox") && sec.isSection("hitbox")) {
            ConfigSection hb = sec.section("hitbox");
            if (hb.has("width")) hitboxW = (float) Math.max(0.2, Math.min(6.0, hb.getDouble("width", 0.85)));
            if (hb.has("height")) hitboxH = (float) Math.max(0.2, Math.min(8.0, hb.getDouble("height", 1.25)));
        }
        Double holoOffsetY = sec.has("hologram-offset-y")
            ? Math.max(0.4, Math.min(10.0, sec.getDouble("hologram-offset-y", 2.15)))
            : null;

        return new MinionModelSpec(
            type, scale, visible, skin, skinLayers, poseId, inlinePose,
            animationId, idleHeadLook, display, hitboxW, hitboxH, holoOffsetY
        );
    }

    public static @Nullable EntityModelType parseModelType(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String norm = raw.trim().toUpperCase(Locale.ROOT).replace('-', '_');
        return switch (norm) {
            case "PLAYER" -> EntityModelType.PLAYER;
            case "ITEM_DISPLAY", "DISPLAY" -> EntityModelType.ITEM_DISPLAY;
            case "ARMOR_STAND" -> EntityModelType.ARMOR_STAND;
            default -> EntityModelType.ARMOR_STAND;
        };
    }
}
