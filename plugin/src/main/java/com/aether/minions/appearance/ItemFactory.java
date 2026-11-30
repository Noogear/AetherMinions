package com.aether.minions.appearance;

import com.aether.minions.api.appearance.ItemTemplateSpec;
import com.aether.minions.api.appearance.SkinSource;
import com.aether.minions.config.MessageService;
import com.github.retrooper.packetevents.protocol.item.type.ItemType;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.LeatherArmorMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;

/**
 * Paper-native declarative item compiler converting {@link ItemTemplateSpec} to Bukkit and
 * PacketEvents stacks without legacy serialization or synchronous network stalls.
 */
public final class ItemFactory {

    private final MessageService messages;
    private final SkinService skinService;

    public ItemFactory(MessageService messages, SkinService skinService) {
        this.messages = messages;
        this.skinService = skinService;
    }

    public ItemStack buildBukkit(
        ItemTemplateSpec spec,
        @Nullable UUID ownerId,
        @Nullable String ownerName,
        TagResolver... resolvers
    ) {
        if (spec == null || spec.material() == Material.AIR) {
            return ItemStack.empty();
        }
        ItemStack stack = new ItemStack(spec.material());
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return stack;
        }

        if (spec.displayName() != null && !spec.displayName().isBlank()) {
            meta.displayName(messages.deserialize(spec.displayName(), resolvers));
        }

        if (!spec.lore().isEmpty()) {
            List<Component> renderedLore = messages.deserializeLines(spec.lore(), resolvers);
            meta.lore(renderedLore);
        }

        if (spec.customModelData() > 0) {
            meta.setCustomModelData(spec.customModelData());
        }

        if (spec.leatherColorRgb() != null && meta instanceof LeatherArmorMeta leatherMeta) {
            leatherMeta.setColor(Color.fromRGB(spec.leatherColorRgb()));
        }

        if (!spec.enchantments().isEmpty()) {
            var registry = RegistryAccess.registryAccess().getRegistry(RegistryKey.ENCHANTMENT);
            for (Map.Entry<NamespacedKey, Integer> entry : spec.enchantments().entrySet()) {
                Enchantment ench = registry != null ? registry.get(entry.getKey()) : null;
                if (ench != null) {
                    meta.addEnchant(ench, entry.getValue(), true);
                }
            }
        }

        if (spec.skullSkin() != null && meta instanceof SkullMeta skullMeta) {
            applySkullSkin(skullMeta, spec.skullSkin(), ownerId, ownerName);
        }

        meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_ADDITIONAL_TOOLTIP);
        stack.setItemMeta(meta);
        return stack;
    }

    public com.github.retrooper.packetevents.protocol.item.ItemStack buildPacketItem(
        @Nullable ItemTemplateSpec spec,
        @Nullable UUID ownerId,
        @Nullable String ownerName
    ) {
        if (spec == null || spec.material() == Material.AIR) {
            return com.github.retrooper.packetevents.protocol.item.ItemStack.EMPTY;
        }
        if (isPlainMaterial(spec) || Bukkit.getServer() == null) {
            ItemType type = ItemTypes.getByName("minecraft:" + spec.material().name().toLowerCase(Locale.ROOT));
            return type != null
                ? com.github.retrooper.packetevents.protocol.item.ItemStack.builder().type(type).build()
                : com.github.retrooper.packetevents.protocol.item.ItemStack.EMPTY;
        }
        return SpigotConversionUtil.fromBukkitItemStack(buildBukkit(spec, ownerId, ownerName));
    }

    private void applySkullSkin(
        SkullMeta meta,
        SkinSource source,
        @Nullable UUID ownerId,
        @Nullable String ownerName
    ) {
        UUID seedUuid = ownerId != null ? ownerId : UUID.nameUUIDFromBytes("aetherminions-head".getBytes());
        String seedName = ownerName != null ? ownerName : "Minion";
        SkinService.ResolvedSkin resolved = skinService.resolveInstant(source, seedUuid, seedName);
        if (resolved != null) {
            meta.setPlayerProfile(resolved.toBukkitProfile(seedUuid, seedName));
        } else if (source instanceof SkinSource.Named named) {
            String raw = named.identifier();
            if (!raw.startsWith("http://") && !raw.startsWith("https://") && raw.length() <= 16) {
                meta.setPlayerProfile(Bukkit.createProfile(raw));
            }
            skinService.resolveNamedAsync(raw);
        } else if (source instanceof SkinSource.Mirror && ownerId != null) {
            meta.setPlayerProfile(Bukkit.createProfile(ownerId, seedName));
            skinService.resolveAsync(source, ownerId, seedName);
        }
    }

    private static boolean isPlainMaterial(ItemTemplateSpec spec) {
        return spec.customModelData() <= 0
            && spec.leatherColorRgb() == null
            && spec.enchantments().isEmpty()
            && spec.displayName() == null
            && spec.lore().isEmpty()
            && spec.skullSkin() == null;
    }
}
