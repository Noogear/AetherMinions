package com.aether.minions;

import com.aether.item.CustomItemProvider;
import com.aether.minions.service.MinionServiceImpl;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;
import java.util.Collection;
import java.util.List;

record MinionItemProvider(AetherMinionsPlugin plugin, MinionServiceImpl service) implements CustomItemProvider {
    @Override
    public String namespace() {
        return "aetherminions";
    }

    @Override
    public Collection<String> aliases() {
        return List.of("aetherminion");
    }

    @Override
    public boolean isAvailable() {
        return plugin.isEnabled();
    }

    @Override
    public @Nullable ItemStack buildItem(String spec) {
        if (spec == null || spec.isBlank()) {
            return null;
        }
        String[] parts = spec.trim().split(":");
        String jobId = parts[0].trim();
        if (jobId.isEmpty()) {
            return null;
        }
        int level = 1;
        if (parts.length >= 2) {
            try {
                level = Math.max(1, Integer.parseInt(parts[1].trim()));
            } catch (NumberFormatException ex) {
                return null;
            }
        }
        ItemStack built = service.createMinionItem(jobId, level, -1);
        return (built != null && !built.getType().isAir()) ? built : null;
    }

    @Override
    public @Nullable String identifyItem(ItemStack stack) {
        MinionServiceImpl.PlaceItemPayload payload = MinionServiceImpl.parseMinionItem(stack);
        return payload != null ? payload.jobId() + ":" + payload.level() : null;
    }
}
