package com.aether.minions.actor;

import com.aether.minions.api.model.MinionLogType;
import com.aether.minions.api.model.MinionUpgradeEntry;
import com.aether.minions.job.ToolSupport;
import com.aether.minions.storage.MinionStorage;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Custom tool and upgrade-module loadout mutations for {@link MinionActor}.
 */
final class MinionLoadoutOps {

    private final MinionActor actor;

    MinionLoadoutOps(MinionActor actor) {
        this.actor = actor;
    }

    @Nullable ItemStack customTool() {
        return actor.cachedCustomTool != null ? actor.cachedCustomTool.clone() : null;
    }

    @Nullable ItemStack equipCustomTool(UUID actorId, String actorName, @Nullable ItemStack nextTool) {
        ItemStack previous = actor.cachedCustomTool != null ? actor.cachedCustomTool.clone() : null;
        actor.customToolBytes = ToolSupport.serializeTool(nextTool);
        actor.toolDirty = false;
        actor.cachedCustomTool = nextTool != null && !nextTool.getType().isAir() ? nextTool.clone() : null;
        if (actor.cachedCustomTool != null) {
            actor.cachedCustomTool.setAmount(1);
        }
        actor.recompileTickState(actor.services.config());
        actor.applyEquipmentToSceneNode();
        actor.publishChange(true, MinionStorage.DIRTY_CORE);
        actor.syncVisualAndAlertState(actor.services.config().main(), actor.resolveLevelSpec());
        actor.wakeFromDormancy();
        if (nextTool != null && !nextTool.getType().isAir()) {
            actor.log(actorId, actorName, MinionLogType.TOOL_EQUIP, nextTool.getType().name());
        } else if (previous != null) {
            actor.log(actorId, actorName, MinionLogType.TOOL_UNEQUIP, previous.getType().name());
        }
        return previous;
    }

    @Nullable ItemStack unequipCustomTool(UUID actorId, String actorName) {
        return actor.customToolBytes == null ? null : equipCustomTool(actorId, actorName, null);
    }

    @Nullable MinionUpgradeEntry installUpgrade(UUID actorId, String actorName, MinionUpgradeEntry next) {
        MinionUpgradeEntry previous = null;
        for (int i = 0; i < actor.upgrades.size(); i++) {
            if (actor.upgrades.get(i).slotIndex() == next.slotIndex()) {
                previous = actor.upgrades.set(i, next);
                break;
            }
        }
        if (previous == null) {
            actor.upgrades.add(next);
        }
        actor.recompileTickState(actor.services.config());
        actor.publishChange(true, MinionStorage.DIRTY_CORE | MinionStorage.DIRTY_UPGRADES);
        actor.wakeFromDormancy();
        actor.log(actorId, actorName, MinionLogType.UPGRADE_EQUIP, next.moduleId() + "@" + next.slotIndex());
        return previous;
    }

    @Nullable MinionUpgradeEntry removeUpgrade(UUID actorId, String actorName, int slotIndex) {
        for (int i = 0; i < actor.upgrades.size(); i++) {
            if (actor.upgrades.get(i).slotIndex() == slotIndex) {
                MinionUpgradeEntry removed = actor.upgrades.remove(i);
                actor.recompileTickState(actor.services.config());
                actor.publishChange(true, MinionStorage.DIRTY_CORE | MinionStorage.DIRTY_UPGRADES);
                actor.wakeFromDormancy();
                actor.log(actorId, actorName, MinionLogType.UPGRADE_UNEQUIP, removed.moduleId() + "@" + slotIndex);
                return removed;
            }
        }
        return null;
    }

    List<ItemStack> drainRefundableUpgradeItems() {
        if (actor.upgrades.isEmpty()) return List.of();
        long now = System.currentTimeMillis();
        List<ItemStack> out = new ArrayList<>();
        for (MinionUpgradeEntry entry : actor.upgrades) {
            if (entry.isTimed() || entry.isExpired(now)) continue;
            ItemStack item = ToolSupport.deserializeTool(entry.itemBytes());
            if (item != null && !item.getType().isAir()) out.add(item);
        }
        actor.upgrades.clear();
        return out;
    }
}
