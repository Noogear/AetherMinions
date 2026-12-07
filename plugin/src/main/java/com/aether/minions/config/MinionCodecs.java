package com.aether.minions.config;

import com.aether.runtime.PaperMaterials;
import com.aether.config.codec.CodecRegistry;
import com.aether.config.codec.ConfigCodec;
import com.aether.config.diagnostic.ConfigDecodeException;
import com.aether.config.node.ConfigNode;
import com.aether.config.paper.PaperCodecs;
import com.aether.math.FormulaCodecs;
import com.aether.hook.skin.SkinSource;
import com.aether.item.GuiItemSpec;
import com.aether.item.ItemCodecs;
import com.aether.minions.api.model.EntityModelType;
import com.aether.minions.api.model.FilterMode;
import com.aether.minions.api.model.MinionFacing;
import org.bukkit.Material;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Registers Paper/Adventure and AetherMinions v2 domain codecs into {@link CodecRegistry}.
 */
public final class MinionCodecs {

    private MinionCodecs() {
    }

    public static final ConfigCodec<EntityModelType> MODEL_TYPE = PaperCodecs.lenientEnumCodec(
        EntityModelType.class,
        EntityModelType.ARMOR_STAND,
        "实体模型类型"
    );

    public static final ConfigCodec<FilterMode> FILTER_MODE = PaperCodecs.lenientEnumCodec(
        FilterMode.class,
        FilterMode.BLACK_LIST,
        "过滤模式"
    );

    public static final ConfigCodec<MinionFacing> MINION_FACING = PaperCodecs.lenientEnumCodec(
        MinionFacing.class,
        MinionFacing.SOUTH,
        "朝向"
    );

    public static final ConfigCodec<MainConfig.OverflowPolicy> OVERFLOW_POLICY = PaperCodecs.lenientEnumCodec(
        MainConfig.OverflowPolicy.class,
        MainConfig.OverflowPolicy.PAUSE,
        "满仓溢出策略"
    );

    public static final ConfigCodec<MainConfig.ClickAction> CLICK_ACTION = PaperCodecs.lenientEnumCodec(
        MainConfig.ClickAction.class,
        MainConfig.ClickAction.OPEN_MENU,
        "点击动作"
    );

    public static final ConfigCodec<MainConfig.BillboardMode> BILLBOARD_MODE = PaperCodecs.lenientEnumCodec(
        MainConfig.BillboardMode.class,
        MainConfig.BillboardMode.CENTER,
        "全息朝向模式"
    );

    public static final ConfigCodec<MainConfig.TextAlignment> TEXT_ALIGNMENT = PaperCodecs.lenientEnumCodec(
        MainConfig.TextAlignment.class,
        MainConfig.TextAlignment.CENTER,
        "全息对齐方式"
    );

    public static final ConfigCodec<MinionPoseSpec> POSE_SPEC = ConfigCodec.of(
        val -> MinionPoseSpec.parseOptional(val.asSection()),
        (pose, ctx) -> {
            if (pose == null) {
                return ConfigNode.MapNode.ofEntries(List.of());
            }
            List<ConfigNode.MapEntry> entries = new ArrayList<>();
            entries.add(ConfigNode.MapEntry.of("small", ConfigNode.ScalarNode.of(pose.small())));
            entries.add(ConfigNode.MapEntry.of("arms", ConfigNode.ScalarNode.of(pose.arms())));
            entries.add(ConfigNode.MapEntry.of("base-plate", ConfigNode.ScalarNode.of(pose.basePlate())));
            entries.add(ConfigNode.MapEntry.of("crouching", ConfigNode.ScalarNode.of(pose.crouching())));
            entries.add(ConfigNode.MapEntry.of("head", vecNode(pose.head())));
            entries.add(ConfigNode.MapEntry.of("body", vecNode(pose.body())));
            entries.add(ConfigNode.MapEntry.of("left-arm", vecNode(pose.leftArm())));
            entries.add(ConfigNode.MapEntry.of("right-arm", vecNode(pose.rightArm())));
            entries.add(ConfigNode.MapEntry.of("left-leg", vecNode(pose.leftLeg())));
            entries.add(ConfigNode.MapEntry.of("right-leg", vecNode(pose.rightLeg())));
            return ConfigNode.MapNode.ofEntries(entries);
        }
    );

    public static final ConfigCodec<MinionDisplaySpec> DISPLAY_SPEC = ConfigCodec.of(
        val -> MinionDisplaySpec.parseOptional(val.asSection()),
        (disp, ctx) -> {
            if (disp == null) {
                return ConfigNode.MapNode.ofEntries(List.of());
            }
            List<ConfigNode.MapEntry> entries = new ArrayList<>();
            if (disp.displayItem() != null) {
                entries.add(ConfigNode.MapEntry.of("item", ItemCodecs.encodeGuiItemSpec(disp.displayItem())));
            }
            entries.add(ConfigNode.MapEntry.of("scale", vecNode(disp.scale())));
            entries.add(ConfigNode.MapEntry.of("translation", vecNode(disp.translation())));
            entries.add(ConfigNode.MapEntry.of("rotation", vecNode(disp.rotation())));
            entries.add(ConfigNode.MapEntry.of("billboard", ConfigNode.ScalarNode.of(disp.billboard().name())));
            entries.add(ConfigNode.MapEntry.of("transform", ConfigNode.ScalarNode.of(disp.transform())));
            entries.add(ConfigNode.MapEntry.of("interpolation-duration", ConfigNode.ScalarNode.of(disp.interpolationDuration())));
            entries.add(ConfigNode.MapEntry.of("full-bright", ConfigNode.ScalarNode.of(disp.fullBright())));
            entries.add(ConfigNode.MapEntry.of("view-range", ConfigNode.ScalarNode.of(disp.viewRange())));
            return ConfigNode.MapNode.ofEntries(entries);
        }
    );

    public static final ConfigCodec<MinionModelSpec> MODEL_SPEC = ConfigCodec.of(
        val -> MinionModelSpec.parseOptional(val.asSection()),
        (m, ctx) -> {
            if (m == null) {
                return ConfigNode.MapNode.ofEntries(List.of());
            }
            List<ConfigNode.MapEntry> entries = new ArrayList<>();
            if (m.type() != null) entries.add(ConfigNode.MapEntry.of("type", ConfigNode.ScalarNode.of(m.type().name())));
            if (m.scale() != null) entries.add(ConfigNode.MapEntry.of("scale", ConfigNode.ScalarNode.of(m.scale())));
            if (m.visible() != null) entries.add(ConfigNode.MapEntry.of("visible", ConfigNode.ScalarNode.of(m.visible())));
            if (m.playerSkin() != null) entries.add(ConfigNode.MapEntry.of("player-skin", ConfigNode.ScalarNode.of(SkinSource.encode(m.playerSkin()))));
            if (m.poseId() != null) entries.add(ConfigNode.MapEntry.of("pose", ConfigNode.ScalarNode.of(m.poseId())));
            if (m.animationId() != null) entries.add(ConfigNode.MapEntry.of("animation", ConfigNode.ScalarNode.of(m.animationId())));
            if (m.idleHeadLook() != null) entries.add(ConfigNode.MapEntry.of("idle-head-look", ConfigNode.ScalarNode.of(m.idleHeadLook())));
            if (m.display() != null) entries.add(ConfigNode.MapEntry.of("display", DISPLAY_SPEC.encode(m.display(), ctx)));
            if (m.hologramOffsetY() != null) entries.add(ConfigNode.MapEntry.of("hologram-offset-y", ConfigNode.ScalarNode.of(m.hologramOffsetY())));
            return ConfigNode.MapNode.ofEntries(entries);
        }
    );

    public static final ConfigCodec<MinionAnimationSpec> ANIMATION_SPEC = ConfigCodec.of(
        val -> MinionAnimationSpec.parse(val.asSection()),
        (anim, ctx) -> {
            if (anim == null) {
                return ConfigNode.MapNode.ofEntries(List.of());
            }
            List<ConfigNode.MapEntry> entries = new ArrayList<>();
            entries.add(ConfigNode.MapEntry.of("duration-ticks", ConfigNode.ScalarNode.of(anim.durationTicks())));
            entries.add(ConfigNode.MapEntry.of("frame-step-ticks", ConfigNode.ScalarNode.of(anim.frameStepTicks())));
            return ConfigNode.MapNode.ofEntries(entries);
        }
    );

    private static ConfigNode vecNode(MinionPoseSpec.Vec3 vec) {
        return ConfigNode.ListNode.of(List.of(
            ConfigNode.ScalarNode.of(vec.x()),
            ConfigNode.ScalarNode.of(vec.y()),
            ConfigNode.ScalarNode.of(vec.z())
        ));
    }

    public static final ConfigCodec<SkinSource> SKIN_SOURCE = ConfigCodec.of(
        val -> {
            String raw = val.asString("");
            SkinSource parsed = SkinSource.parse(raw);
            if (parsed == null) {
                throw new ConfigDecodeException("皮肤来源不能为空");
            }
            return parsed;
        },
        (src, ctx) -> ConfigNode.ScalarNode.of(SkinSource.encode(src))
    );

    public static final ConfigCodec<GuiItemSpec> GUI_ITEM = ItemCodecs.GUI_ITEM_SPEC;

    public static CodecRegistry registerDefaults(CodecRegistry registry) {
        PaperCodecs.registerDefaults(registry);
        FormulaCodecs.registerDefaults(registry);
        return registry
            .register(EntityModelType.class, MODEL_TYPE)
            .register(FilterMode.class, FILTER_MODE)
            .register(MinionFacing.class, MINION_FACING)
            .register(MainConfig.OverflowPolicy.class, OVERFLOW_POLICY)
            .register(MainConfig.ClickAction.class, CLICK_ACTION)
            .register(MainConfig.BillboardMode.class, BILLBOARD_MODE)
            .register(MainConfig.TextAlignment.class, TEXT_ALIGNMENT)
            .register(MinionPoseSpec.class, POSE_SPEC)
            .register(MinionDisplaySpec.class, DISPLAY_SPEC)
            .register(MinionModelSpec.class, MODEL_SPEC)
            .register(MinionAnimationSpec.class, ANIMATION_SPEC)
            .register(SkinSource.class, SKIN_SOURCE)
            .register(GuiItemSpec.class, GUI_ITEM);
    }

    public static Material parseMaterial(@Nullable String raw, Material fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        Material mat = PaperMaterials.find(raw.trim());
        return mat != null ? mat : fallback;
    }
}
