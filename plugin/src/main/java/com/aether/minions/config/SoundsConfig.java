package com.aether.minions.config;

import com.aether.config.annotation.Header;
import com.aether.config.annotation.Version;
import com.aether.config.paper.SoundSpec;
import org.bukkit.entity.Player;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Sound presets configuration ({@code settings/sounds.yml}) dispatching native Paper sounds via {@link SoundSpec}.
 */
@Header({
    "AetherMinions 音效配置文件（支持 'SOUND_KEY;SOURCE;音量;音调' / 'SOUND_KEY;音量;音调'，设 none 静音）"
})
@Version(value = 2, key = "sounds-version", autoBackup = true)
public record SoundsConfig(Map<String, SoundSpec> sounds) {

    private static final Map<String, SoundSpec> DEFAULT_SOUNDS = createDefaultMap();
    public static final SoundsConfig DEFAULT = new SoundsConfig(DEFAULT_SOUNDS);

    public SoundsConfig {
        if (sounds == null || sounds.isEmpty()) {
            sounds = DEFAULT_SOUNDS;
        } else {
            Map<String, SoundSpec> merged = new LinkedHashMap<>(DEFAULT_SOUNDS);
            for (Map.Entry<String, SoundSpec> e : sounds.entrySet()) {
                if (e.getKey() != null && !e.getKey().isBlank()) {
                    merged.put(e.getKey().trim(), e.getValue() != null ? e.getValue() : SoundSpec.NONE);
                }
            }
            sounds = Map.copyOf(merged);
        }
    }

    public void play(Player player, String key) {
        if (player == null || key == null) {
            return;
        }
        SoundSpec spec = sounds.get(key);
        if (spec != null && !spec.isSilent()) {
            spec.play(player);
        }
    }

    private static Map<String, SoundSpec> createDefaultMap() {
        Map<String, SoundSpec> s = new LinkedHashMap<>();
        s.put("ui-click", SoundSpec.parse("minecraft:ui.button.click;MASTER;0.6;1.2"));
        s.put("menu-open", SoundSpec.parse("minecraft:block.chest.open;MASTER;0.6;1.0"));
        s.put("menu-close", SoundSpec.parse("minecraft:block.chest.close;MASTER;0.6;1.0"));
        s.put("minion-placed", SoundSpec.parse("minecraft:entity.armor_stand.place;BLOCKS;0.9;1.0"));
        s.put("minion-picked-up", SoundSpec.parse("minecraft:entity.item.pickup;PLAYERS;0.9;1.1"));
        s.put("minion-upgraded", SoundSpec.parse("minecraft:entity.player.levelup;PLAYERS;0.8;1.3"));
        s.put("minion-rotated", SoundSpec.parse("minecraft:entity.armor_stand.hit;PLAYERS;0.7;1.2"));
        s.put("minion-fed", SoundSpec.parse("minecraft:entity.generic.eat;PLAYERS;0.8;1.0"));
        s.put("exp-collected", SoundSpec.parse("minecraft:entity.experience_orb.pickup;PLAYERS;0.8;1.0"));
        s.put("chest-linked", SoundSpec.parse("minecraft:block.chest.open;BLOCKS;0.7;1.3"));
        s.put("chest-unlinked", SoundSpec.parse("minecraft:block.chest.close;BLOCKS;0.7;0.9"));
        s.put("storage-took", SoundSpec.parse("minecraft:entity.item.pickup;PLAYERS;0.7;1.2"));
        s.put("storage-smelted", SoundSpec.parse("minecraft:block.furnace.fire_crackle;BLOCKS;0.9;1.1"));
        s.put("storage-sold", SoundSpec.parse("minecraft:entity.experience_orb.pickup;PLAYERS;0.8;1.4"));
        s.put("purchased", SoundSpec.parse("minecraft:entity.player.levelup;PLAYERS;0.9;1.2"));
        s.put("error", SoundSpec.parse("minecraft:entity.villager.no;PLAYERS;0.7;1.0"));
        // Dedicated per-action feedback sounds (defaulting to clean UI/action cues, customizable independently)
        s.put("toggle-working", SoundSpec.parse("minecraft:ui.button.click;MASTER;0.6;1.15"));
        s.put("toggle-hologram", SoundSpec.parse("minecraft:ui.button.click;MASTER;0.6;1.15"));
        s.put("toggle-particle", SoundSpec.parse("minecraft:ui.button.click;MASTER;0.6;1.15"));
        s.put("toggle-storage", SoundSpec.parse("minecraft:ui.button.click;MASTER;0.6;1.15"));
        s.put("particle-changed", SoundSpec.parse("minecraft:entity.experience_orb.pickup;PLAYERS;0.6;1.5"));
        s.put("skin-changed", SoundSpec.parse("minecraft:item.armor.equip_leather;PLAYERS;0.8;1.1"));
        s.put("trust-added", SoundSpec.parse("minecraft:entity.experience_orb.pickup;PLAYERS;0.7;1.3"));
        s.put("trust-removed", SoundSpec.parse("minecraft:block.lever.click;PLAYERS;0.7;0.8"));
        s.put("upgrade-equipped", SoundSpec.parse("minecraft:entity.player.levelup;PLAYERS;0.8;1.3"));
        s.put("upgrade-removed", SoundSpec.parse("minecraft:ui.button.click;MASTER;0.6;1.2"));
        s.put("tool-equipped", SoundSpec.parse("minecraft:item.armor.equip_iron;PLAYERS;0.8;1.2"));
        s.put("tool-unequipped", SoundSpec.parse("minecraft:ui.button.click;MASTER;0.6;1.0"));
        s.put("renamed", SoundSpec.parse("minecraft:block.anvil.use;BLOCKS;0.6;1.4"));
        return Map.copyOf(s);
    }
}
