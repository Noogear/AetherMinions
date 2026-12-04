package com.aether.minions.config;

import com.aether.config.annotation.Comment;
import com.aether.config.annotation.Default;
import com.aether.config.annotation.Header;
import com.aether.config.annotation.Version;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Declarative schema for {@code settings/particles.yml}, defining selectable minion particles,
 * icons, permissions, and optional purchase/switch prices.
 */
@Header({
    "AetherMinions 工偶粒子目录配置文件",
    "可自由增删可选粒子、绑定图标材质、权限节点或切换价格（0 表示免费）"
})
@Version(value = 1, key = "particles-version", autoBackup = true)
public record ParticlesConfig(
    @Comment("可选粒子清单（键为粒子内部 ID / 原版 Particle 名，按配置顺序展示在菜单中）")
    Map<String, ParticleEntry> particles
) {

    public record ParticleEntry(
        @Comment("原版 Particle 名称（如 HAPPY_VILLAGER / FLAME / END_ROD）")
        String particle,
        @Comment("菜单展示名称（支持 MiniMessage，留空则显示粒子名）")
        @Default("") String displayName,
        @Comment("菜单展示图标材质（默认 BLAZE_POWDER）")
        @Default("BLAZE_POWDER") String icon,
        @Comment("解锁所需权限节点（留空表示所有人可用）")
        @Default("") String permission,
        @Comment("切换或解锁该粒子所需费用（0 表示免费）")
        @Default("0.0") double price
    ) {
        public ParticleEntry {
            particle = (particle == null || particle.isBlank()) ? "HAPPY_VILLAGER" : particle.trim().toUpperCase(Locale.ROOT);
            displayName = displayName == null ? "" : displayName;
            icon = (icon == null || icon.isBlank()) ? "BLAZE_POWDER" : icon.trim();
            permission = permission == null ? "" : permission.trim();
            if (!Double.isFinite(price) || price < 0.0) {
                price = 0.0;
            }
        }
    }

    public static final ParticlesConfig DEFAULT = new ParticlesConfig(defaultEntries());

    public ParticlesConfig {
        if (particles == null || particles.isEmpty()) {
            particles = defaultEntries();
        } else {
            Map<String, ParticleEntry> normalized = new LinkedHashMap<>();
            for (Map.Entry<String, ParticleEntry> e : particles.entrySet()) {
                if (e.getKey() == null || e.getKey().isBlank() || e.getValue() == null) {
                    continue;
                }
                normalized.put(e.getKey().trim(), e.getValue());
            }
            particles = Collections.unmodifiableMap(normalized);
        }
    }

    public List<Map.Entry<String, ParticleEntry>> orderedEntries() {
        return List.copyOf(particles.entrySet());
    }

    public @Nullable ParticleEntry find(@Nullable String idOrParticle) {
        if (idOrParticle == null || idOrParticle.isBlank()) {
            return null;
        }
        String key = idOrParticle.trim();
        ParticleEntry exact = particles.get(key);
        if (exact != null) {
            return exact;
        }
        for (Map.Entry<String, ParticleEntry> e : particles.entrySet()) {
            if (e.getKey().equalsIgnoreCase(key) || e.getValue().particle().equalsIgnoreCase(key)) {
                return e.getValue();
            }
        }
        return null;
    }

    private static Map<String, ParticleEntry> defaultEntries() {
        Map<String, ParticleEntry> map = new LinkedHashMap<>();
        map.put("HAPPY_VILLAGER", new ParticleEntry("HAPPY_VILLAGER", "<green>绿意生机", "EMERALD", "", 0.0));
        map.put("FLAME", new ParticleEntry("FLAME", "<gold>炽热火焰", "BLAZE_POWDER", "", 0.0));
        map.put("SOUL_FIRE_FLAME", new ParticleEntry("SOUL_FIRE_FLAME", "<aqua>灵魂蓝焰", "SOUL_TORCH", "", 0.0));
        map.put("HEART", new ParticleEntry("HEART", "<light_purple>暖心桃心", "POPPY", "", 0.0));
        map.put("END_ROD", new ParticleEntry("END_ROD", "<white>末地星光", "END_ROD", "", 0.0));
        map.put("ENCHANT", new ParticleEntry("ENCHANT", "<#a78bfa>奥术符文", "ENCHANTED_BOOK", "", 0.0));
        map.put("CHERRY_LEAVES", new ParticleEntry("CHERRY_LEAVES", "<#f9a8d4>樱花飘雪", "CHERRY_LEAVES", "", 0.0));
        map.put("CLOUD", new ParticleEntry("CLOUD", "<gray>轻盈云雾", "FEATHER", "", 0.0));
        map.put("WAX_ON", new ParticleEntry("WAX_ON", "<yellow>鎏金星辉", "HONEYCOMB", "", 0.0));
        map.put("ELECTRIC_SPARK", new ParticleEntry("ELECTRIC_SPARK", "<#38bdf8>跃动电弧", "LIGHTNING_ROD", "", 0.0));
        map.put("TOTEM_OF_UNDYING", new ParticleEntry("TOTEM_OF_UNDYING", "<green>不死光辉", "TOTEM_OF_UNDYING", "", 0.0));
        map.put("DRAGON_BREATH", new ParticleEntry("DRAGON_BREATH", "<#c084fc>末影龙息", "DRAGON_BREATH", "", 0.0));
        return Collections.unmodifiableMap(map);
    }
}
