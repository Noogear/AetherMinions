package com.aether.minions.config;

import com.aether.config.codec.CodecRegistry;
import com.aether.config.codec.ConfigCodec;
import com.aether.config.diagnostic.ConfigDecodeException;
import com.aether.config.node.ConfigNode;
import com.aether.config.paper.PaperCodecs;
import com.aether.config.view.ConfigSection;
import com.aether.config.view.ConfigValue;
import com.aether.minions.api.appearance.ItemTemplateSpec;
import com.aether.minions.api.appearance.SkinSource;
import com.aether.minions.api.model.EntityModelType;
import com.aether.minions.api.model.FilterMode;
import com.aether.minions.api.model.MinionFacing;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Registers Paper/Adventure codecs and AetherMinions domain codecs into {@link CodecRegistry}.
 */
public final class MinionCodecs {

    private MinionCodecs() {
    }

    public static final ConfigCodec<EntityModelType> MODEL_TYPE = enumCodec(
        EntityModelType.class,
        EntityModelType.ARMOR_STAND,
        "实体模型类型"
    );

    public static final ConfigCodec<FilterMode> FILTER_MODE = enumCodec(
        FilterMode.class,
        FilterMode.BLACK_LIST,
        "过滤模式"
    );

    public static final ConfigCodec<MinionFacing> MINION_FACING = enumCodec(
        MinionFacing.class,
        MinionFacing.SOUTH,
        "朝向"
    );

    public static final ConfigCodec<MainConfig.DatabaseType> DATABASE_TYPE = enumCodec(
        MainConfig.DatabaseType.class,
        MainConfig.DatabaseType.SQLITE,
        "数据库类型"
    );

    public static final ConfigCodec<MainConfig.OverflowPolicy> OVERFLOW_POLICY = enumCodec(
        MainConfig.OverflowPolicy.class,
        MainConfig.OverflowPolicy.PAUSE,
        "满仓溢出策略"
    );

    public static final ConfigCodec<MainConfig.ClickAction> CLICK_ACTION = enumCodec(
        MainConfig.ClickAction.class,
        MainConfig.ClickAction.OPEN_MENU,
        "点击动作"
    );

    public static final ConfigCodec<MainConfig.BillboardMode> BILLBOARD_MODE = enumCodec(
        MainConfig.BillboardMode.class,
        MainConfig.BillboardMode.CENTER,
        "全息朝向模式"
    );

    public static final ConfigCodec<MainConfig.TextAlignment> TEXT_ALIGNMENT = enumCodec(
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
        (src, ctx) -> ConfigNode.ScalarNode.of(encodeSkinSource(src))
    );

    public static final ConfigCodec<ItemTemplateSpec> ITEM_TEMPLATE = ConfigCodec.of(
        val -> {
            if (val.node() instanceof ConfigNode.ScalarNode) {
                Material mat = parseMaterial(val.asString("STONE"), Material.STONE);
                return ItemTemplateSpec.ofMaterial(mat);
            }
            ConfigSection sec = val.asSection();
            return parseItemSection(sec, Material.STONE);
        },
        (spec, ctx) -> {
            List<ConfigNode.MapEntry> entries = new java.util.ArrayList<>();
            entries.add(ConfigNode.MapEntry.of("material", ConfigNode.ScalarNode.of(spec.material().name())));
            if (spec.customModelData() > 0) {
                entries.add(ConfigNode.MapEntry.of("custom-model-data", ConfigNode.ScalarNode.of(spec.customModelData())));
            }
            if (spec.leatherColorRgb() != null) {
                entries.add(ConfigNode.MapEntry.of("color", ConfigNode.ScalarNode.of(String.format("#%06X", spec.leatherColorRgb() & 0xFFFFFF))));
            }
            if (spec.displayName() != null) {
                entries.add(ConfigNode.MapEntry.of("name", ConfigNode.ScalarNode.of(spec.displayName())));
            }
            if (!spec.lore().isEmpty()) {
                List<ConfigNode> loreNodes = spec.lore().stream()
                    .<ConfigNode>map(ConfigNode.ScalarNode::of)
                    .toList();
                entries.add(ConfigNode.MapEntry.of("lore", ConfigNode.ListNode.of(loreNodes)));
            }
            if (spec.skullSkin() != null) {
                entries.add(ConfigNode.MapEntry.of("skin", ConfigNode.ScalarNode.of(encodeSkinSource(spec.skullSkin()))));
            }
            if (!spec.enchantments().isEmpty()) {
                List<ConfigNode.MapEntry> enchEntries = new java.util.ArrayList<>();
                spec.enchantments().forEach((k, lvl) ->
                    enchEntries.add(ConfigNode.MapEntry.of(k.asString(), ConfigNode.ScalarNode.of(lvl)))
                );
                entries.add(ConfigNode.MapEntry.of("enchantments", ConfigNode.MapNode.ofEntries(enchEntries)));
            }
            return ConfigNode.MapNode.ofEntries(entries);
        }
    );

    public static CodecRegistry registerDefaults(CodecRegistry registry) {
        PaperCodecs.registerDefaults(registry);
        return registry
            .register(EntityModelType.class, MODEL_TYPE)
            .register(FilterMode.class, FILTER_MODE)
            .register(MinionFacing.class, MINION_FACING)
            .register(MainConfig.DatabaseType.class, DATABASE_TYPE)
            .register(MainConfig.OverflowPolicy.class, OVERFLOW_POLICY)
            .register(MainConfig.ClickAction.class, CLICK_ACTION)
            .register(MainConfig.BillboardMode.class, BILLBOARD_MODE)
            .register(MainConfig.TextAlignment.class, TEXT_ALIGNMENT)
            .register(MinionPoseSpec.class, POSE_SPEC)
            .register(SkinSource.class, SKIN_SOURCE)
            .register(ItemTemplateSpec.class, ITEM_TEMPLATE);
    }

    public static ItemTemplateSpec parseItemSection(@Nullable ConfigSection sec, Material fallback) {
        if (sec == null || sec.isEmpty()) {
            return ItemTemplateSpec.ofMaterial(fallback);
        }
        String matRaw = sec.getString("material", fallback.name());
        SkinSource inlineHead = null;
        if (matRaw != null && matRaw.trim().toLowerCase(Locale.ROOT).startsWith("head:")) {
            inlineHead = SkinSource.parse(matRaw.trim().substring("head:".length()).trim());
            matRaw = "PLAYER_HEAD";
        }
        Material material = parseMaterial(matRaw, fallback);
        int cmd = sec.getInt("custom-model-data", 0);
        Integer rgb = parseRgbOrNull(sec.getString("color", null));
        String name = sec.has("name") ? sec.getString("name", null) : null;
        List<String> lore = sec.has("lore") ? sec.getStringList("lore") : List.of();
        SkinSource skin = inlineHead;
        Map<NamespacedKey, Integer> enchantments = parseEnchantments(sec.section("enchantments"));
        return new ItemTemplateSpec(material, cmd, rgb, enchantments, name, lore, skin);
    }

    public static Material parseMaterial(@Nullable String raw, Material fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        Material mat = Material.matchMaterial(raw.trim());
        return mat != null ? mat : fallback;
    }

    public static Map<NamespacedKey, Integer> parseEnchantments(@Nullable ConfigSection sec) {
        if (sec == null || sec.isEmpty()) {
            return Map.of();
        }
        Map<NamespacedKey, Integer> result = new LinkedHashMap<>();
        var registry = Bukkit.getServer() != null
            ? RegistryAccess.registryAccess().getRegistry(RegistryKey.ENCHANTMENT)
            : null;
        for (String key : sec.keys()) {
            NamespacedKey ns = NamespacedKey.fromString(key.trim().toLowerCase(Locale.ROOT));
            if (ns != null && (registry == null || registry.get(ns) != null)) {
                int lvl = Math.max(1, sec.getInt(key, 1));
                result.put(ns, lvl);
            }
        }
        return result;
    }

    public static @Nullable Integer parseRgbOrNull(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.contains(",")) {
            String[] parts = trimmed.split(",");
            if (parts.length == 3) {
                try {
                    int r = clampByte(Integer.parseInt(parts[0].trim()));
                    int g = clampByte(Integer.parseInt(parts[1].trim()));
                    int b = clampByte(Integer.parseInt(parts[2].trim()));
                    return (r << 16) | (g << 8) | b;
                } catch (NumberFormatException ignored) {
                    return null;
                }
            }
        }
        String hex = trimmed.startsWith("#") ? trimmed.substring(1) : trimmed;
        if (hex.startsWith("0x") || hex.startsWith("0X")) {
            hex = hex.substring(2);
        }
        try {
            return Integer.parseInt(hex, 16) & 0xFFFFFF;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    public static int parseArgb(@Nullable String raw, int fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String trimmed = raw.trim();
        if ("transparent".equalsIgnoreCase(trimmed) || "none".equalsIgnoreCase(trimmed)) {
            return 0;
        }
        String hex = trimmed.startsWith("#") ? trimmed.substring(1) : trimmed;
        if (hex.startsWith("0x") || hex.startsWith("0X")) {
            hex = hex.substring(2);
        }
        try {
            long parsed = Long.parseLong(hex, 16);
            if (hex.length() <= 6) {
                parsed |= 0xFF000000L;
            }
            return (int) parsed;
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    public static String encodeSkinSource(SkinSource source) {
        return switch (source) {
            case SkinSource.Mirror ignored -> "mirror";
            case SkinSource.Named named -> named.identifier();
            case SkinSource.Texture tex -> tex.signature() != null
                ? "base64:" + tex.value() + "|" + tex.signature()
                : "base64:" + tex.value();
        };
    }

    private static int clampByte(int value) {
        return Math.max(0, Math.min(255, value));
    }

    private static <E extends Enum<E>> ConfigCodec<E> enumCodec(Class<E> enumClass, E defaultValue, String label) {
        return ConfigCodec.of(
            val -> {
                String raw = val.asNonBlankString();
                if (raw == null) {
                    return defaultValue;
                }
                try {
                    return Enum.valueOf(enumClass, raw.trim().toUpperCase(Locale.ROOT).replace('-', '_'));
                } catch (IllegalArgumentException ex) {
                    throw new ConfigDecodeException("无效的" + label + ": '" + raw + "'");
                }
            },
            (e, ctx) -> ConfigNode.ScalarNode.of(e.name())
        );
    }
}
