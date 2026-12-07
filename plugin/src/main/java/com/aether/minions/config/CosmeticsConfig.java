package com.aether.minions.config;

import com.aether.config.annotation.Comment;
import com.aether.config.annotation.Default;
import com.aether.config.annotation.Header;
import com.aether.config.annotation.Version;
import com.aether.item.GuiItemSpec;
import com.aether.minions.api.appearance.MinionSkinSpec;
import com.aether.minions.api.model.EntityModelType;
import com.aether.text.SoundSpec;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Unified declarative cosmetics & feedback catalog ({@code settings/cosmetics.yml}):
 * skin presets (supporting {@code ARMOR_STAND}, {@code PLAYER}, and {@code ITEM_DISPLAY}),
 * particle presets, named pose presets, keyframe/wave animations, and sound cues.
 */
@Header({
    "AetherMinions 外观、动作与音效统一资产库 (v2.0)",
    "1. skins:      皮肤预设（支持 ARMOR_STAND 盔甲架 / PLAYER 玩家 / ITEM_DISPLAY 3D自定义物品模型）",
    "2. particles:  工作粒子目录（含展示名、图标、权限与切换价格，菜单直接展示）",
    "3. poses:      命名姿势库（供工种、皮肤与状态反应复用）",
    "4. animations: 声明式动作动画库（支持 WAVE / DOUBLE_WAVE / KEYFRAME 与 ITEM_DISPLAY 脉冲动画）",
    "5. sounds:     交互与事件音效表（设为 \"none\" 即可静音）"
})
@Version(value = 2, key = "cosmetics-version", autoBackup = true)
public record CosmeticsConfig(
    @Comment("皮肤预设表（皮肤 ID -> 配置）")
    Map<String, SkinEntry> skins,
    @Comment("可选工作粒子清单（按配置顺序展示在菜单）")
    Map<String, ParticleEntry> particles,
    @Comment("命名姿势预设库（如 mini_default / paused_droop / hungry_droop）")
    Map<String, MinionPoseSpec> poses,
    @Comment("声明式工作动画库（如 swing / chop / cast / harvest / feed / inspect / mech_pulse / none）")
    Map<String, MinionAnimationSpec> animations,
    @Comment("音效预设表（格式：SOUND_KEY;SOURCE;音量;音调，设为 none 关闭）")
    Map<String, SoundSpec> sounds
) {

    public record ArmorOverride(
        @Comment("统一皮革护甲染色（#RRGGBB，未单独配色的部位自动继承）")
        @Nullable String color,
        @Nullable GuiItemSpec helmet,
        @Nullable GuiItemSpec chestplate,
        @Nullable GuiItemSpec leggings,
        @Nullable GuiItemSpec boots,
        @Nullable GuiItemSpec offHand
    ) {
        public static final ArmorOverride EMPTY = new ArmorOverride(null, null, null, null, null, null);

        public ArmorOverride withInheritedColor() {
            if (color == null || color.isBlank()) {
                return this;
            }
            String c = color.trim();
            return new ArmorOverride(
                c,
                helmet,
                chestplate != null ? chestplate.withColorIfMissing(c) : null,
                leggings != null ? leggings.withColorIfMissing(c) : null,
                boots != null ? boots.withColorIfMissing(c) : null,
                offHand
            );
        }
    }

    public record SkinEntry(
        @Comment("皮肤显示名称（支持 MiniMessage）")
        String displayName,
        @Comment("皮肤详细描述（在皮肤菜单中直接展示）")
        List<String> description,
        @Comment("模型配置（type / scale / visible / player-skin / pose / animation / display）")
        @Nullable MinionModelSpec model,
        @Comment("装备覆写（helmet / chestplate / leggings / boots / off-hand；省略部位沿用工种默认）")
        @Nullable ArmorOverride armor,
        @Comment("是否继承工偶当前等级的 scale 成长体型（true=使用等级体型，false=使用皮肤自身 scale）")
        @Default("false") boolean inheritLevelScale,
        @Comment("使用该皮肤所需权限节点（留空表示所有玩家可用）")
        @Default("") String permission,
        @Comment("菜单展示图标材质/头颅（仅决定图标原型，标题与描述优先采用 display-name 与 description）")
        @Nullable GuiItemSpec icon
    ) {
        public SkinEntry {
            displayName = (displayName == null || displayName.isBlank()) ? "Skin" : displayName;
            description = description == null ? List.of() : List.copyOf(description);
            permission = permission == null ? "" : permission.trim();
            armor = armor != null ? armor.withInheritedColor() : ArmorOverride.EMPTY;
        }

        public EntityModelType resolvedModelType() {
            return model != null ? model.resolvedType() : EntityModelType.ARMOR_STAND;
        }

        public MinionSkinSpec toApiSpec(String id) {
            MinionModelSpec m = model != null ? model : MinionModelSpec.DEFAULT;
            ArmorOverride a = armor != null ? armor : ArmorOverride.EMPTY;
            return new MinionSkinSpec(
                id,
                displayName,
                description,
                m.resolvedType(),
                m.scale(),
                m.visible(),
                m.playerSkin(),
                m.display() != null ? m.display().displayItem() : null,
                a.helmet(),
                a.chestplate(),
                a.leggings(),
                a.boots(),
                a.offHand(),
                m.poseId(),
                m.animationId(),
                inheritLevelScale,
                permission
            );
        }
    }

    public record ParticleEntry(
        @Comment("原版无附加数据粒子名（如 HAPPY_VILLAGER / FLAME / END_ROD）")
        String particle,
        @Comment("菜单展示名称（支持 MiniMessage）")
        @Default("") String displayName,
        @Comment("可选菜单附加描述")
        List<String> description,
        @Comment("菜单图标材质（默认 BLAZE_POWDER）")
        @Default("BLAZE_POWDER") String icon,
        @Comment("使用权限节点（留空表示免费解锁）")
        @Default("") String permission,
        @Comment("每次切换费用（0 表示免费）")
        @Default("0.0") double price
    ) {
        public ParticleEntry {
            particle = (particle == null || particle.isBlank()) ? "HAPPY_VILLAGER" : particle.trim().toUpperCase(Locale.ROOT);
            displayName = displayName == null ? "" : displayName;
            description = description == null ? List.of() : List.copyOf(description);
            icon = (icon == null || icon.isBlank()) ? "BLAZE_POWDER" : icon.trim();
            permission = permission == null ? "" : permission.trim();
            if (!Double.isFinite(price) || price < 0.0) price = 0.0;
        }

        public String effectiveDisplayName() {
            return displayName.isBlank() ? particle : displayName;
        }
    }

    public static final CosmeticsConfig DEFAULT = new CosmeticsConfig(
        defaultSkins(),
        defaultParticles(),
        defaultPoses(),
        defaultAnimations(),
        defaultSounds()
    );

    public CosmeticsConfig {
        skins = normalizeLowerMap(skins, defaultSkins());
        particles = normalizePreserveMap(particles, defaultParticles());
        poses = mergeDefaultsLower(poses, defaultPoses());
        animations = mergeDefaultsLower(animations, defaultAnimations());
        sounds = mergeDefaultsPreserve(sounds, defaultSounds());
    }

    public List<Map.Entry<String, ParticleEntry>> orderedParticles() {
        return List.copyOf(particles.entrySet());
    }

    public @Nullable ParticleEntry findParticle(@Nullable String idOrParticle) {
        if (idOrParticle == null || idOrParticle.isBlank()) return null;
        String key = idOrParticle.trim();
        ParticleEntry exact = particles.get(key);
        if (exact != null) return exact;
        for (Map.Entry<String, ParticleEntry> e : particles.entrySet()) {
            if (e.getKey().equalsIgnoreCase(key) || e.getValue().particle().equalsIgnoreCase(key)) {
                return e.getValue();
            }
        }
        return null;
    }

    public MinionPoseSpec resolvePose(@Nullable String id, MinionPoseSpec fallback) {
        if (id == null || id.isBlank()) return fallback;
        MinionPoseSpec found = poses.get(id.trim().toLowerCase(Locale.ROOT));
        return found != null ? found : fallback;
    }

    public MinionAnimationSpec resolveAnimation(@Nullable String id, MinionAnimationSpec fallback) {
        if (id == null || id.isBlank()) return fallback;
        MinionAnimationSpec found = animations.get(id.trim().toLowerCase(Locale.ROOT));
        return found != null ? found : fallback;
    }

    public void playSound(@Nullable Player player, @Nullable String key) {
        if (player == null || key == null) return;
        SoundSpec spec = sounds.get(key);
        if (spec != null && !spec.isSilent()) {
            spec.play(player);
        }
    }

    public Map<String, MinionAnimationSpec.CompiledAnimation> compileAnimations(int defaultFrameStepTicks) {
        Map<String, MinionAnimationSpec.CompiledAnimation> out = new LinkedHashMap<>(animations.size());
        for (Map.Entry<String, MinionAnimationSpec> e : animations.entrySet()) {
            out.put(e.getKey(), e.getValue().compile(defaultFrameStepTicks));
        }
        return Collections.unmodifiableMap(out);
    }

    private static <V> Map<String, V> normalizeLowerMap(@Nullable Map<String, V> raw, Map<String, V> fallback) {
        if (raw == null || raw.isEmpty()) return fallback;
        Map<String, V> out = new LinkedHashMap<>();
        raw.forEach((k, v) -> {
            if (k != null && !k.isBlank() && v != null) out.put(k.trim().toLowerCase(Locale.ROOT), v);
        });
        return Collections.unmodifiableMap(out);
    }

    private static <V> Map<String, V> normalizePreserveMap(@Nullable Map<String, V> raw, Map<String, V> fallback) {
        if (raw == null || raw.isEmpty()) return fallback;
        Map<String, V> out = new LinkedHashMap<>();
        raw.forEach((k, v) -> {
            if (k != null && !k.isBlank() && v != null) out.put(k.trim(), v);
        });
        return Collections.unmodifiableMap(out);
    }

    private static <V> Map<String, V> mergeDefaultsLower(@Nullable Map<String, V> raw, Map<String, V> defaults) {
        Map<String, V> merged = new LinkedHashMap<>(defaults);
        if (raw != null) {
            raw.forEach((k, v) -> {
                if (k != null && !k.isBlank() && v != null) merged.put(k.trim().toLowerCase(Locale.ROOT), v);
            });
        }
        return Collections.unmodifiableMap(merged);
    }

    private static Map<String, SoundSpec> mergeDefaultsPreserve(@Nullable Map<String, SoundSpec> raw, Map<String, SoundSpec> defaults) {
        Map<String, SoundSpec> merged = new LinkedHashMap<>(defaults);
        if (raw != null) {
            raw.forEach((k, v) -> {
                if (k != null && !k.isBlank()) merged.put(k.trim(), v != null ? v : SoundSpec.NONE);
            });
        }
        return Collections.unmodifiableMap(merged);
    }

    private static GuiItemSpec armorPiece(String mat, @Nullable String color, @Nullable String head) {
        return new GuiItemSpec(
            mat, 1, null, List.of(), false, false, null, head, color, List.of(), null,
            Map.of(), null, null, null, null, null, false, null, null, null,
            List.of(), List.of(), List.of(), List.of(), List.of()
        );
    }

    private static Map<String, SkinEntry> defaultSkins() {
        Map<String, SkinEntry> map = new LinkedHashMap<>();
        map.put("cyber-knight", new SkinEntry(
            "<aqua>赛博骑士",
            List.of("<gray>模型: <yellow>盔甲架精细战甲", "<gray>蓝晶战甲 + 副手灵魂灯笼"),
            new MinionModelSpec(EntityModelType.ARMOR_STAND, 1.0, true, null, null, "mini_default", null, null, null, null, null, null, null),
            new ArmorOverride(
                null,
                armorPiece("PLAYER_HEAD", null, "mirror"),
                armorPiece("LEATHER_CHESTPLATE", "#00D4FF", null),
                armorPiece("LEATHER_LEGGINGS", "#0088CC", null),
                armorPiece("LEATHER_BOOTS", "#004466", null),
                GuiItemSpec.simple("SOUL_LANTERN")
            ),
            true,
            "aetherminions.skin.cyber_knight",
            GuiItemSpec.simple("DIAMOND_HELMET")
        ));
        map.put("owner-mirror", new SkinEntry(
            "<gold>分身傀儡（迷你真人）",
            List.of("<gray>模型: <gold>迷你玩家分身 (0.58x)", "<gray>实时同步主人自身皮肤"),
            new MinionModelSpec(EntityModelType.PLAYER, 0.58, true, com.aether.hook.skin.SkinSource.MIRROR, MinionModelSpec.ALL_SKIN_LAYERS, null, null, null, null, null, null, null, null),
            new ArmorOverride(null, null, GuiItemSpec.simple("IRON_CHESTPLATE"), null, GuiItemSpec.simple("IRON_BOOTS"), null),
            false,
            "aetherminions.skin.owner_mirror",
            armorPiece("PLAYER_HEAD", null, "mirror")
        ));
        map.put("crimson-mage", new SkinEntry(
            "<red>绯红术士",
            List.of("<gray>模型: <yellow>盔甲架术士袍", "<gray>红石核心头饰与深红法师袍"),
            new MinionModelSpec(EntityModelType.ARMOR_STAND, 1.0, true, null, null, "mini_default", null, "inspect", null, null, null, null, null),
            new ArmorOverride(
                null,
                GuiItemSpec.simple("REDSTONE_BLOCK"),
                armorPiece("LEATHER_CHESTPLATE", "#D12828", null),
                armorPiece("LEATHER_LEGGINGS", "#8C1515", null),
                armorPiece("LEATHER_BOOTS", "#450808", null),
                GuiItemSpec.simple("BLAZE_ROD")
            ),
            true,
            "aetherminions.skin.crimson_mage",
            GuiItemSpec.simple("BLAZE_POWDER")
        ));
        map.put("aether-drone", new SkinEntry(
            "<gradient:#67e8f9:#a855f7>以太浮晶机核（3D展示）",
            List.of("<gray>模型: <light_purple>ITEM_DISPLAY 悬浮 3D 模型", "<gray>可直接替换为 ce:/ia: 自定义模型物品"),
            new MinionModelSpec(
                EntityModelType.ITEM_DISPLAY, 1.0, true, null, null, null, null, "mech_pulse", false,
                new MinionDisplaySpec(
                    GuiItemSpec.simple("AMETHYST_CLUSTER"),
                    new MinionPoseSpec.Vec3(0.95f, 0.95f, 0.95f),
                    new MinionPoseSpec.Vec3(0.0f, 0.85f, 0.0f),
                    MinionPoseSpec.Vec3.ZERO,
                    MainConfig.BillboardMode.VERTICAL,
                    "FIXED",
                    3,
                    true,
                    1.0f
                ),
                0.85f, 1.35f, 1.85
            ),
            ArmorOverride.EMPTY,
            false,
            "aetherminions.skin.aether_drone",
            GuiItemSpec.simple("AMETHYST_CLUSTER")
        ));
        return Collections.unmodifiableMap(map);
    }

    private static Map<String, ParticleEntry> defaultParticles() {
        Map<String, ParticleEntry> map = new LinkedHashMap<>();
        map.put("HAPPY_VILLAGER", new ParticleEntry("HAPPY_VILLAGER", "<green>绿意生机", List.of(), "EMERALD", "", 0.0));
        map.put("FLAME", new ParticleEntry("FLAME", "<gold>炽热火焰", List.of(), "BLAZE_POWDER", "", 0.0));
        map.put("SOUL_FIRE_FLAME", new ParticleEntry("SOUL_FIRE_FLAME", "<aqua>灵魂蓝焰", List.of(), "SOUL_TORCH", "", 0.0));
        map.put("HEART", new ParticleEntry("HEART", "<light_purple>暖心桃心", List.of(), "POPPY", "", 0.0));
        map.put("END_ROD", new ParticleEntry("END_ROD", "<white>末地星光", List.of(), "END_ROD", "", 0.0));
        map.put("ENCHANT", new ParticleEntry("ENCHANT", "<#a78bfa>奥术符文", List.of(), "ENCHANTED_BOOK", "", 0.0));
        map.put("CHERRY_LEAVES", new ParticleEntry("CHERRY_LEAVES", "<#f9a8d4>樱花飘雪", List.of(), "CHERRY_LEAVES", "", 0.0));
        map.put("CLOUD", new ParticleEntry("CLOUD", "<gray>轻盈云雾", List.of(), "FEATHER", "", 0.0));
        map.put("WAX_ON", new ParticleEntry("WAX_ON", "<yellow>鎏金星辉", List.of(), "HONEYCOMB", "", 0.0));
        map.put("ELECTRIC_SPARK", new ParticleEntry("ELECTRIC_SPARK", "<#38bdf8>跃动电弧", List.of(), "LIGHTNING_ROD", "", 0.0));
        map.put("TOTEM_OF_UNDYING", new ParticleEntry("TOTEM_OF_UNDYING", "<green>不死光辉", List.of(), "TOTEM_OF_UNDYING", "", 0.0));
        map.put("DRAGON_BREATH", new ParticleEntry("DRAGON_BREATH", "<#c084fc>末影龙息", List.of(), "DRAGON_BREATH", "", 0.0));
        return Collections.unmodifiableMap(map);
    }

    private static Map<String, MinionPoseSpec> defaultPoses() {
        Map<String, MinionPoseSpec> map = new LinkedHashMap<>();
        map.put("mini_default", MinionPoseSpec.DEFAULT_MINI);
        map.put("paused_droop", MinionPoseSpec.PAUSED_DROOP);
        map.put("hungry_droop", MinionPoseSpec.HUNGRY_DROOP);
        map.put("standard_standing", MinionPoseSpec.DEFAULT_MINI.withSmall(false));
        return Collections.unmodifiableMap(map);
    }

    private static Map<String, MinionAnimationSpec> defaultAnimations() {
        Map<String, MinionAnimationSpec> map = new LinkedHashMap<>();
        map.put("none", MinionAnimationSpec.NONE);
        map.put("swing", MinionAnimationSpec.DEFAULT_SWING);
        map.put("chop", MinionAnimationSpec.DEFAULT_CHOP);
        map.put("cast", MinionAnimationSpec.DEFAULT_CAST);
        map.put("harvest", MinionAnimationSpec.DEFAULT_HARVEST);
        map.put("feed", MinionAnimationSpec.DEFAULT_FEED);
        map.put("inspect", MinionAnimationSpec.DEFAULT_INSPECT);
        map.put("mech_pulse", MinionAnimationSpec.DEFAULT_MECH_PULSE);
        return Collections.unmodifiableMap(map);
    }

    private static Map<String, SoundSpec> defaultSounds() {
        Map<String, SoundSpec> s = new LinkedHashMap<>();
        s.put("ui-click", SoundSpec.parse("minecraft:ui.button.click;MASTER;0.6;1.2"));
        s.put("menu-open", SoundSpec.parse("minecraft:block.chest.open;MASTER;0.6;1.0"));
        s.put("menu-close", SoundSpec.parse("minecraft:block.chest.close;MASTER;0.6;1.0"));
        s.put("minion-placed", SoundSpec.parse("minecraft:entity.armor_stand.place;BLOCKS;0.9;1.0"));
        s.put("minion-picked-up", SoundSpec.parse("minecraft:entity.item.pickup;PLAYERS;0.9;1.1"));
        s.put("minion-upgraded", SoundSpec.parse("minecraft:entity.player.levelup;PLAYERS;0.8;1.3"));
        s.put("level-evolve", SoundSpec.parse("minecraft:ui.toast.challenge_complete;PLAYERS;0.75;1.25"));
        s.put("minion-rotated", SoundSpec.parse("minecraft:entity.armor_stand.hit;PLAYERS;0.7;1.2"));
        s.put("minion-fed", SoundSpec.parse("minecraft:entity.generic.eat;PLAYERS;0.8;1.0"));
        s.put("smart-feed", SoundSpec.parse("minecraft:entity.generic.eat;PLAYERS;0.8;1.15"));
        s.put("smart-fuel", SoundSpec.parse("minecraft:item.firecharge.use;PLAYERS;0.7;1.2"));
        s.put("exp-collected", SoundSpec.parse("minecraft:entity.experience_orb.pickup;PLAYERS;0.8;1.0"));
        s.put("chest-linked", SoundSpec.parse("minecraft:block.chest.open;BLOCKS;0.7;1.3"));
        s.put("chest-unlinked", SoundSpec.parse("minecraft:block.chest.close;BLOCKS;0.7;0.9"));
        s.put("storage-took", SoundSpec.parse("minecraft:entity.item.pickup;PLAYERS;0.7;1.2"));
        s.put("storage-smelted", SoundSpec.parse("minecraft:block.furnace.fire_crackle;BLOCKS;0.9;1.1"));
        s.put("storage-sold", SoundSpec.parse("minecraft:entity.experience_orb.pickup;PLAYERS;0.8;1.4"));
        s.put("purchased", SoundSpec.parse("minecraft:entity.player.levelup;PLAYERS;0.9;1.2"));
        s.put("error", SoundSpec.parse("minecraft:entity.villager.no;PLAYERS;0.7;1.0"));
        s.put("toggle-working", SoundSpec.parse("minecraft:ui.button.click;MASTER;0.6;1.15"));
        s.put("toggle-hologram", SoundSpec.parse("minecraft:ui.button.click;MASTER;0.6;1.15"));
        s.put("toggle-particle", SoundSpec.parse("minecraft:ui.button.click;MASTER;0.6;1.15"));
        s.put("toggle-storage", SoundSpec.parse("minecraft:ui.button.click;MASTER;0.6;1.15"));
        s.put("particle-changed", SoundSpec.parse("minecraft:entity.experience_orb.pickup;PLAYERS;0.6;1.5"));
        s.put("particle-preview", SoundSpec.parse("minecraft:block.amethyst_block.chime;PLAYERS;0.7;1.3"));
        s.put("skin-changed", SoundSpec.parse("minecraft:item.armor.equip_leather;PLAYERS;0.8;1.1"));
        s.put("trust-added", SoundSpec.parse("minecraft:entity.experience_orb.pickup;PLAYERS;0.7;1.3"));
        s.put("trust-removed", SoundSpec.parse("minecraft:block.lever.click;PLAYERS;0.7;0.8"));
        s.put("upgrade-equipped", SoundSpec.parse("minecraft:entity.player.levelup;PLAYERS;0.8;1.3"));
        s.put("upgrade-removed", SoundSpec.parse("minecraft:ui.button.click;MASTER;0.6;1.2"));
        s.put("tool-equipped", SoundSpec.parse("minecraft:item.armor.equip_iron;PLAYERS;0.8;1.2"));
        s.put("tool-unequipped", SoundSpec.parse("minecraft:ui.button.click;MASTER;0.6;1.0"));
        s.put("renamed", SoundSpec.parse("minecraft:block.anvil.use;BLOCKS;0.6;1.4"));
        s.put("batch-action", SoundSpec.parse("minecraft:entity.player.levelup;PLAYERS;0.7;1.4"));
        return Collections.unmodifiableMap(s);
    }
}
