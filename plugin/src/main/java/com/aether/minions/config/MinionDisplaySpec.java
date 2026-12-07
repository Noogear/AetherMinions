package com.aether.minions.config;

import com.aether.config.view.ConfigSection;
import com.aether.item.GuiItemSpec;
import com.aether.item.ItemCodecs;
import org.bukkit.entity.ItemDisplay;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;

/**
 * Declarative configuration for {@code ITEM_DISPLAY} virtual minion visuals,
 * natively compatible with vanilla 26.3+ {@code item-model}, {@code custom-model-data},
 * and third-party custom item/block plugins ({@code ce:}, {@code ia:}, {@code nexo:}, {@code oraxen:}).
 */
public record MinionDisplaySpec(
    @Nullable GuiItemSpec displayItem,
    MinionPoseSpec.Vec3 scale,
    MinionPoseSpec.Vec3 translation,
    MinionPoseSpec.Vec3 rotation,
    MainConfig.BillboardMode billboard,
    String transform,
    int interpolationDuration,
    boolean fullBright,
    float viewRange
) {

    public static final MinionPoseSpec.Vec3 UNIT_SCALE = new MinionPoseSpec.Vec3(1.0f, 1.0f, 1.0f);
    public static final MinionPoseSpec.Vec3 DEFAULT_TRANSLATION = new MinionPoseSpec.Vec3(0.0f, 0.75f, 0.0f);

    public static final MinionDisplaySpec DEFAULT = new MinionDisplaySpec(
        GuiItemSpec.simple("AMETHYST_CLUSTER"),
        UNIT_SCALE,
        DEFAULT_TRANSLATION,
        MinionPoseSpec.Vec3.ZERO,
        MainConfig.BillboardMode.FIXED,
        "FIXED",
        2,
        false,
        1.0f
    );

    public MinionDisplaySpec {
        if (scale == null) scale = UNIT_SCALE;
        if (translation == null) translation = DEFAULT_TRANSLATION;
        if (rotation == null) rotation = MinionPoseSpec.Vec3.ZERO;
        if (billboard == null) billboard = MainConfig.BillboardMode.FIXED;
        if (transform == null || transform.isBlank()) transform = "FIXED";
        interpolationDuration = Math.max(0, Math.min(40, interpolationDuration));
        if (!Float.isFinite(viewRange) || viewRange <= 0.0f) viewRange = 1.0f;
    }

    public byte transformOrdinal() {
        try {
            return (byte) ItemDisplay.ItemDisplayTransform.valueOf(transform.trim().toUpperCase(Locale.ROOT)).ordinal();
        } catch (IllegalArgumentException ignored) {
            return 7; // FIXED
        }
    }

    public MinionDisplaySpec mergeOver(@Nullable MinionDisplaySpec base) {
        if (base == null) {
            return this;
        }
        return new MinionDisplaySpec(
            this.displayItem != null ? this.displayItem : base.displayItem,
            this.scale != null ? this.scale : base.scale,
            this.translation != null ? this.translation : base.translation,
            this.rotation != null ? this.rotation : base.rotation,
            this.billboard != null ? this.billboard : base.billboard,
            (this.transform != null && !this.transform.isBlank()) ? this.transform : base.transform,
            this.interpolationDuration,
            this.fullBright,
            this.viewRange
        );
    }

    public static @Nullable MinionDisplaySpec parseOptional(@Nullable ConfigSection sec) {
        if (sec == null || sec.isEmpty()) {
            return null;
        }
        GuiItemSpec item = null;
        if (sec.has("item")) {
            item = parseItem(sec, "item");
        } else if (sec.has("display-item")) {
            item = parseItem(sec, "display-item");
        }
        MinionPoseSpec.Vec3 scale = parseScaleVec(sec, "scale", UNIT_SCALE);
        MinionPoseSpec.Vec3 translation = parseVec(sec, "translation", DEFAULT_TRANSLATION);
        MinionPoseSpec.Vec3 rotation = parseVec(sec, "rotation", MinionPoseSpec.Vec3.ZERO);
        MainConfig.BillboardMode billboard = parseBillboard(sec.getString("billboard", "FIXED"));
        String transform = sec.getString("transform", sec.getString("display-transform", "FIXED"));
        int interp = sec.getInt("interpolation-duration", 2);
        boolean fullBright = sec.getBoolean("full-bright", false);
        float viewRange = (float) sec.getDouble("view-range", 1.0);
        return new MinionDisplaySpec(item, scale, translation, rotation, billboard, transform, interp, fullBright, viewRange);
    }

    private static @Nullable GuiItemSpec parseItem(ConfigSection sec, String key) {
        if (sec.isSection(key)) {
            return ItemCodecs.parseGuiItemSpec(sec.section(key));
        }
        String scalar = sec.getString(key, null);
        return (scalar == null || scalar.isBlank()) ? null : GuiItemSpec.simple(scalar.trim());
    }

    private static MinionPoseSpec.Vec3 parseScaleVec(ConfigSection sec, String key, MinionPoseSpec.Vec3 fallback) {
        if (!sec.has(key)) {
            return fallback;
        }
        List<String> list = sec.getStringList(key);
        if (list.size() >= 3) {
            return MinionPoseSpec.Vec3.parse(list, fallback);
        }
        String raw = sec.getString(key, null);
        if (raw != null && !raw.isBlank()) {
            String trimmed = raw.trim();
            if (trimmed.contains(",") || trimmed.contains(" ")) {
                return MinionPoseSpec.Vec3.parse(trimmed, fallback);
            }
            try {
                float uniform = Math.max(0.05f, Math.min(8.0f, Float.parseFloat(trimmed)));
                return new MinionPoseSpec.Vec3(uniform, uniform, uniform);
            } catch (NumberFormatException ignored) {
            }
        }
        return fallback;
    }

    private static MinionPoseSpec.Vec3 parseVec(ConfigSection sec, String key, MinionPoseSpec.Vec3 fallback) {
        if (!sec.has(key)) {
            return fallback;
        }
        List<String> list = sec.getStringList(key);
        if (list.size() >= 3) {
            return MinionPoseSpec.Vec3.parse(list, fallback);
        }
        return MinionPoseSpec.Vec3.parse(sec.getString(key, null), fallback);
    }

    private static MainConfig.BillboardMode parseBillboard(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return MainConfig.BillboardMode.FIXED;
        }
        try {
            return MainConfig.BillboardMode.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return MainConfig.BillboardMode.FIXED;
        }
    }
}
