package com.aether.minions.config;

import com.aether.config.codec.CodecRegistry;
import com.aether.config.codec.ConfigCodec;
import com.aether.config.diagnostic.ConfigDecodeException;
import com.aether.config.node.ConfigNode;
import com.aether.config.paper.PaperCodecs;
import com.aether.math.FormulaCodecs;
import com.aether.config.paper.PaperCodecs;
import com.aether.hook.skin.SkinSource;
import com.aether.item.GuiItemSpec;
import com.aether.item.ItemCodecs;
import com.aether.minions.api.model.EntityModelType;
import com.aether.minions.api.model.FilterMode;
import com.aether.minions.api.model.MinionFacing;
import org.bukkit.Material;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Registers Paper/Adventure and AetherMinions domain codecs into {@link CodecRegistry}.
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
            List<ConfigNode.MapEntry> entries = new java.util.ArrayList<>();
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
            .register(SkinSource.class, SKIN_SOURCE)
            .register(GuiItemSpec.class, GUI_ITEM);
    }

    public static Material parseMaterial(@Nullable String raw, Material fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        Material mat = Material.matchMaterial(raw.trim());
        return mat != null ? mat : fallback;
    }
}
