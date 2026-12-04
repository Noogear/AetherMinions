package com.aether.minions.config;

import com.aether.config.annotation.Comment;
import com.aether.config.annotation.Header;
import com.aether.config.annotation.Version;
import com.aether.item.GuiItemSpec;
import com.aether.minions.api.appearance.MinionSkinSpec;
import com.aether.hook.skin.SkinSource;
import com.aether.minions.api.model.EntityModelType;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Declarative cosmetic skin presets ({@code skins.yml}) supporting both {@code ARMOR_STAND}
 * dressed rigs and full {@code PLAYER} virtual NPCs.
 */
@Header({
    "AetherMinions 皮肤库配置",
    "支持两种外观类型:",
    "  1. ARMOR_STAND: 使用头颅 + 护甲搭配展示外观",
    "  2. PLAYER: 纯发包玩家模型，支持 mirror（主人皮肤）/ 玩家名 / URL（SkinsRestorer）/ base64"
})
@Version(value = 1, key = "skins-version", autoBackup = true)
public record SkinsConfig(
    @Comment("皮肤 ID -> 皮肤配置条目")
    Map<String, SkinEntry> skins
) {

    public static final SkinsConfig DEFAULT = createDefault();

    public SkinsConfig {
        if (skins == null) {
            skins = DEFAULT.skins();
        }
    }

    public record SkinEntry(
        String displayName,
        EntityModelType modelType,
        String playerSkin,
        @Nullable GuiItemSpec helmet,
        @Nullable GuiItemSpec chestplate,
        @Nullable GuiItemSpec leggings,
        @Nullable GuiItemSpec boots,
        String permission,
        @Nullable GuiItemSpec icon,
        @Nullable MinionPoseSpec pose,
        @Nullable String animationStyle
    ) {
        public SkinEntry(
            String displayName,
            EntityModelType modelType,
            String playerSkin,
            @Nullable GuiItemSpec helmet,
            @Nullable GuiItemSpec chestplate,
            @Nullable GuiItemSpec leggings,
            @Nullable GuiItemSpec boots,
            String permission,
            @Nullable GuiItemSpec icon
        ) {
            this(displayName, modelType, playerSkin, helmet, chestplate, leggings, boots, permission, icon, null, null);
        }

        public MinionSkinSpec toApiSpec(String id) {
            return new MinionSkinSpec(
                id,
                displayName != null ? displayName : id,
                modelType != null ? modelType : EntityModelType.ARMOR_STAND,
                SkinSource.parse(playerSkin),
                helmet,
                chestplate,
                leggings,
                boots,
                permission
            );
        }
    }

    private static SkinsConfig createDefault() {
        Map<String, SkinEntry> map = new LinkedHashMap<>();
        map.put("cyber-knight", new SkinEntry(
            "<aqua>赛博骑士",
            EntityModelType.ARMOR_STAND,
            null,
            new GuiItemSpec("PLAYER_HEAD", 1, null, List.of(), false, false, null, null, "mirror", null, List.of(), null, Map.of(), null, null, null, null, null, false, null, null, null, List.of(), List.of(), List.of(), List.of(), List.of()),
            new GuiItemSpec("LEATHER_CHESTPLATE", 1, null, List.of(), false, false, null, null, null, "#00D4FF", List.of(), null, Map.of(), null, null, null, null, null, false, null, null, null, List.of(), List.of(), List.of(), List.of(), List.of()),
            new GuiItemSpec("LEATHER_LEGGINGS", 1, null, List.of(), false, false, null, null, null, "#0088CC", List.of(), null, Map.of(), null, null, null, null, null, false, null, null, null, List.of(), List.of(), List.of(), List.of(), List.of()),
            new GuiItemSpec("LEATHER_BOOTS", 1, null, List.of(), false, false, null, null, null, "#004466", List.of(), null, Map.of(), null, null, null, null, null, false, null, null, null, List.of(), List.of(), List.of(), List.of(), List.of()),
            "aetherminions.skin.cyber_knight",
            new GuiItemSpec("DIAMOND_HELMET", 1, "<aqua>赛博骑士皮肤", List.of("<gray>切换为赛博骑士盔甲外观"), false, false, null, null, null, null, List.of(), null, Map.of(), null, null, null, null, null, false, null, null, null, List.of(), List.of(), List.of(), List.of(), List.of())
        ));
        map.put("owner-mirror", new SkinEntry(
            "<gold>分身傀儡（真人模型）",
            EntityModelType.PLAYER,
            "mirror",
            null,
            GuiItemSpec.simple("IRON_CHESTPLATE"),
            null,
            GuiItemSpec.simple("IRON_BOOTS"),
            "aetherminions.skin.owner_mirror",
            new GuiItemSpec("PLAYER_HEAD", 1, "<gold>主人分身（玩家模型）", List.of("<gray>以真人玩家实体形象出现", "<gray>实时镜像主人自身皮肤"), false, false, null, null, "mirror", null, List.of(), null, Map.of(), null, null, null, null, null, false, null, null, null, List.of(), List.of(), List.of(), List.of(), List.of())
        ));
        map.put("crimson-mage", new SkinEntry(
            "<red>绯红术士",
            EntityModelType.ARMOR_STAND,
            null,
            GuiItemSpec.simple("REDSTONE_BLOCK"),
            new GuiItemSpec("LEATHER_CHESTPLATE", 1, null, List.of(), false, false, null, null, null, "#D12828", List.of(), null, Map.of(), null, null, null, null, null, false, null, null, null, List.of(), List.of(), List.of(), List.of(), List.of()),
            new GuiItemSpec("LEATHER_LEGGINGS", 1, null, List.of(), false, false, null, null, null, "#8C1515", List.of(), null, Map.of(), null, null, null, null, null, false, null, null, null, List.of(), List.of(), List.of(), List.of(), List.of()),
            new GuiItemSpec("LEATHER_BOOTS", 1, null, List.of(), false, false, null, null, null, "#450808", List.of(), null, Map.of(), null, null, null, null, null, false, null, null, null, List.of(), List.of(), List.of(), List.of(), List.of()),
            "aetherminions.skin.crimson_mage",
            new GuiItemSpec("BLAZE_POWDER", 1, "<red>绯红术士皮肤", List.of("<gray>烈焰红主题装扮"), false, false, null, null, null, null, List.of(), null, Map.of(), null, null, null, null, null, false, null, null, null, List.of(), List.of(), List.of(), List.of(), List.of())
        ));
        return new SkinsConfig(map);
    }
}
