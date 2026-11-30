package com.aether.minions.config;

import com.aether.config.annotation.Header;
import com.aether.config.annotation.Version;
import org.bukkit.Sound;
import org.bukkit.entity.Player;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Sound presets configuration ({@code sounds.yml}) dispatching native Paper player sounds.
 */
@Header({
    "AetherMinions 音效配置文件（格式: 'SOUND_KEY;音量;音调'，空字符串表示静音）"
})
@Version(value = 1, key = "sounds-version", autoBackup = true)
public record SoundsConfig(Map<String, String> sounds) {

    private static final Map<String, String> DEFAULT_SOUNDS = createDefaultMap();
    public static final SoundsConfig DEFAULT = new SoundsConfig(DEFAULT_SOUNDS);

    public SoundsConfig {
        if (sounds == null || sounds.isEmpty()) {
            sounds = DEFAULT_SOUNDS;
        } else {
            Map<String, String> merged = new LinkedHashMap<>(DEFAULT_SOUNDS);
            merged.putAll(sounds);
            sounds = Map.copyOf(merged);
        }
    }

    public void play(Player player, String key) {
        if (player == null) {
            return;
        }
        String spec = sounds.get(key);
        if (spec == null || spec.isBlank()) {
            return;
        }
        String[] parts = spec.split(";");
        String soundName = parts[0].trim();
        float volume = parts.length >= 2 ? parseFloat(parts[1], 0.8f) : 0.8f;
        float pitch = parts.length >= 3 ? parseFloat(parts[2], 1.0f) : 1.0f;
        player.playSound(player.getLocation(), soundName.toLowerCase().replace('_', '.'), volume, pitch);
    }

    private static float parseFloat(String raw, float fallback) {
        try {
            return Float.parseFloat(raw.trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static Map<String, String> createDefaultMap() {
        Map<String, String> s = new LinkedHashMap<>();
        s.put("ui-click", "minecraft:ui.button.click;0.6;1.2");
        s.put("minion-placed", "minecraft:entity.armor_stand.place;0.9;1.0");
        s.put("minion-picked-up", "minecraft:entity.item.pickup;0.9;1.1");
        s.put("minion-upgraded", "minecraft:entity.player.levelup;0.8;1.3");
        s.put("minion-rotated", "minecraft:entity.armor_stand.hit;0.7;1.2");
        s.put("minion-fed", "minecraft:entity.generic.eat;0.8;1.0");
        s.put("exp-collected", "minecraft:entity.experience_orb.pickup;0.8;1.0");
        s.put("chest-linked", "minecraft:block.chest.open;0.7;1.3");
        s.put("chest-unlinked", "minecraft:block.chest.close;0.7;0.9");
        s.put("storage-took", "minecraft:entity.item.pickup;0.7;1.2");
        s.put("storage-smelted", "minecraft:block.furnace.fire_crackle;0.9;1.1");
        s.put("storage-sold", "minecraft:entity.experience_orb.pickup;0.8;1.4");
        s.put("purchased", "minecraft:entity.player.levelup;0.9;1.2");
        s.put("error", "minecraft:entity.villager.no;0.7;1.0");
        return Map.copyOf(s);
    }
}
