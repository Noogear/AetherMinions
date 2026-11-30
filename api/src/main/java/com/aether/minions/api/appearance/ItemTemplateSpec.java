package com.aether.minions.api.appearance;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Declarative item blueprint built natively with Paper ItemStack / Registry / Adventure APIs.
 */
public record ItemTemplateSpec(
    Material material,
    int customModelData,
    @Nullable Integer leatherColorRgb,
    Map<NamespacedKey, Integer> enchantments,
    @Nullable String displayName,
    List<String> lore,
    @Nullable SkinSource skullSkin
) {

    public ItemTemplateSpec {
        Objects.requireNonNull(material, "material");
        enchantments = enchantments == null ? Map.of() : Map.copyOf(enchantments);
        lore = lore == null ? List.of() : List.copyOf(lore);
    }

    public static ItemTemplateSpec ofMaterial(Material material) {
        return new ItemTemplateSpec(material, 0, null, Map.of(), null, List.of(), null);
    }
}
