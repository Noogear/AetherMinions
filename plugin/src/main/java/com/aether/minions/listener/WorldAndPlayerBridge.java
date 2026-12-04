package com.aether.minions.listener;

import com.aether.minions.actor.MinionActor;
import com.aether.minions.api.event.MinionChestLinkEvent;
import com.aether.runtime.spatial.BlockPos;
import com.aether.minions.api.model.MinionFacing;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.config.JobSpec;
import com.aether.config.paper.MessageBundle;
import com.aether.protection.ProtectionProbeEvent;
import com.aether.minions.job.SlayerJob;
import com.aether.minions.runtime.MinionRuntime;
import com.aether.minions.service.MinionServiceImpl;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

import java.util.UUID;

/**
 * Lightweight Bukkit/Folia bridge synchronizing chunk residency, player spatial tracking,
 * owner online/skin state, chest-link clicks, minion deployment, and Slayer loot capture.
 */
public final class WorldAndPlayerBridge implements Listener {

    private final MinionRuntime runtime;

    public WorldAndPlayerBridge(MinionRuntime runtime) {
        this.runtime = runtime;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkLoad(ChunkLoadEvent event) {
        runtime.loadedChunks().markLoaded(event.getWorld().getName(), event.getChunk().getX(), event.getChunk().getZ());
        runtime.onChunkLoaded(event.getWorld().getName(), event.getChunk().getX(), event.getChunk().getZ());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkUnload(ChunkUnloadEvent event) {
        runtime.loadedChunks().markUnloaded(event.getWorld().getName(), event.getChunk().getX(), event.getChunk().getZ());
        runtime.onChunkUnloaded(event.getWorld().getName(), event.getChunk().getX(), event.getChunk().getZ());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldUnload(WorldUnloadEvent event) {
        runtime.loadedChunks().removeWorld(event.getWorld().getName());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        runtime.onlineOwners().markOnline(player.getUniqueId());
        runtime.updateOwnerName(player.getUniqueId(), player.getName());
        runtime.triggerOfflineCatchupForOwner(player);
        if (runtime.skinService().refreshIfChanged(player)) {
            runtime.handleOwnerSkinUpdate(player.getUniqueId());
        }
        runtime.spatialIndex().trackPlayerJoinOrTeleport(player, player.getLocation(), runtime.shardGroup().primaryShard());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        runtime.onlineOwners().markOffline(uuid);
        runtime.cancelChestLink(uuid);
        runtime.protection().invalidatePlayer(uuid);
        runtime.spatialIndex().untrackPlayer(uuid);
        runtime.interactionRouter().clearPlayerDebounce(uuid);
        runtime.limits().invalidate(uuid);
        runtime.invalidatePlayerPapiCaches(uuid);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerMove(PlayerMoveEvent event) {
        runtime.spatialIndex().trackPlayerMove(
            event.getPlayer(),
            event.getFrom(),
            event.getTo(),
            runtime.shardGroup().primaryShard()
        );
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerTeleport(PlayerTeleportEvent event) {
        if (event.getTo() != null) {
            runtime.spatialIndex().trackPlayerJoinOrTeleport(
                event.getPlayer(),
                event.getTo(),
                runtime.shardGroup().primaryShard()
            );
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldChange(PlayerChangedWorldEvent event) {
        Player player = event.getPlayer();
        if (runtime.skinService().refreshIfChanged(player)) {
            runtime.handleOwnerSkinUpdate(player.getUniqueId());
        }
        runtime.spatialIndex().trackPlayerJoinOrTeleport(player, player.getLocation(), runtime.shardGroup().primaryShard());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerRespawn(PlayerRespawnEvent event) {
        Player player = event.getPlayer();
        if (runtime.skinService().refreshIfChanged(player)) {
            runtime.handleOwnerSkinUpdate(player.getUniqueId());
        }
        runtime.spatialIndex().trackPlayerJoinOrTeleport(
            player,
            event.getRespawnLocation(),
            runtime.shardGroup().primaryShard()
        );
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityDeath(EntityDeathEvent event) {
        SlayerJob.handleEntityDeathEvent(event);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = false)
    public void onPlayerInteract(PlayerInteractEvent event) {
        if (ProtectionProbeEvent.isProbe(event)) {
            return;
        }
        EquipmentSlot hand = event.getHand();
        if (hand != EquipmentSlot.HAND && hand != EquipmentSlot.OFF_HAND) {
            return;
        }
        Player player = event.getPlayer();

        // 绑定箱子走独立的 HIGHEST 处理器（见 onChestLinkInteract），这里只处理放置。
        if (runtime.activeChestLinkMinion(player.getUniqueId()) != null) {
            return;
        }

        if (event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getClickedBlock() == null) {
            return;
        }
        ItemStack inHand = player.getInventory().getItem(hand);
        MinionServiceImpl.PlaceItemPayload payload = MinionServiceImpl.parseMinionItem(inHand);
        if (payload == null) {
            return;
        }

        event.setCancelled(true);
        handlePlaceMinion(player, hand, inHand, payload, event.getClickedBlock(), event.getBlockFace());
    }

    /**
     * Chest binding, handled at {@link EventPriority#HIGHEST} on the real event.
     * Whether another plugin cancelled this right-click is itself the authorisation answer, so no
     * synthetic probe is dispatched here. {@code ignoreCancelled} stays false on purpose: a silent
     * skip would leave the player with an unresponsive click and nothing in the logs.
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onChestLinkInteract(PlayerInteractEvent event) {
        if (ProtectionProbeEvent.isProbe(event)) {
            return;
        }
        EquipmentSlot hand = event.getHand();
        if (hand != EquipmentSlot.HAND && hand != EquipmentSlot.OFF_HAND) {
            return;
        }
        Player player = event.getPlayer();
        UUID pendingMinionId = runtime.activeChestLinkMinion(player.getUniqueId());
        if (pendingMinionId == null) {
            return;
        }
        if (event.isCancelled()) {
            // Either genuine protection (region, lock) or a false positive (inventory transition, shop GUI).
            // Refuse the binding either way, but say who blocked it so it stays diagnosable.
            if (runtime.protection().config().reportCulprit()) {
                Block clicked = event.getClickedBlock();
                runtime.plugin().getLogger().info(String.format(
                    "[chest-link] binding blocked: player=%s action=%s block=%s — an external listener cancelled the interact event. "
                        + "If this is a false positive, add its plugin/class to protection.ignored-listeners.",
                    player.getName(),
                    event.getAction(),
                    clicked == null ? "null" : clicked.getType() + "@" + clicked.getX() + "," + clicked.getY() + "," + clicked.getZ()
                ));
            }
            runtime.cancelChestLink(player.getUniqueId());
            runtime.config().messages().send(player, "chest.linking-cancelled");
            return;
        }
        event.setCancelled(true);
        handleChestLinkInteraction(
            player, pendingMinionId, event.getAction(), event.getClickedBlock(), event.getBlockFace());
    }

    private void handleChestLinkInteraction(
        Player player,
        UUID minionId,
        Action action,
        Block clickedBlock,
        BlockFace face
    ) {
        if (action == Action.RIGHT_CLICK_AIR || action == Action.LEFT_CLICK_AIR || player.isSneaking() || clickedBlock == null) {
            runtime.cancelChestLink(player.getUniqueId());
            runtime.config().messages().send(player, "chest.linking-cancelled");
            return;
        }
        MinionActor actor = runtime.actor(minionId);
        if (actor == null) {
            runtime.cancelChestLink(player.getUniqueId());
            runtime.config().messages().send(player, "minion.not-found");
            return;
        }
        if (!com.aether.minions.job.RegionJobSupport.isSupportedChestBlock(clickedBlock)) {
            runtime.config().messages().send(player, "chest.invalid-block");
            runtime.config().sounds().play(player, "error");
            return;
        }

        MinionSnapshot snap = actor.snapshot();
        BlockPos chestPos = BlockPos.of(clickedBlock.getLocation());
        int maxDist = runtime.config().main().gameplay().maxChestLinkDistance();
        if (!snap.position().isSameWorld(chestPos) || snap.position().distance(chestPos) > maxDist) {
            runtime.config().messages().send(player, "chest.too-far", MessageBundle.unparsed("max", String.valueOf(maxDist)));
            runtime.config().sounds().play(player, "error");
            return;
        }
        // 保护判定已经在事件层完成：本处理器注册在 HIGHEST + ignoreCancelled=true，
        // 能走到这里就说明没有任何插件否决这次右键，因此不再重复派发假事件探针。
        // 注意：canOpenContainer 仍保留给「工偶自动入库」等无玩家动作的路径使用。

        MinionChestLinkEvent linkEvent = new MinionChestLinkEvent(player, snap, chestPos);
        Bukkit.getPluginManager().callEvent(linkEvent);
        if (linkEvent.isCancelled()) {
            return;
        }

        runtime.cancelChestLink(player.getUniqueId());
        actor.shard().execute(() -> actor.linkChest(player.getUniqueId(), player.getName(), chestPos));
        runtime.config().messages().send(
            player,
            "chest.linked",
            MessageBundle.unparsed("x", String.valueOf(chestPos.x())),
            MessageBundle.unparsed("y", String.valueOf(chestPos.y())),
            MessageBundle.unparsed("z", String.valueOf(chestPos.z()))
        );
        runtime.config().sounds().play(player, "chest-linked");
    }

    private void handlePlaceMinion(
        Player player,
        EquipmentSlot hand,
        ItemStack inHand,
        MinionServiceImpl.PlaceItemPayload payload,
        Block clickedBlock,
        BlockFace face
    ) {
        Block targetBlock = clickedBlock.getRelative(face);
        if (!targetBlock.isReplaceable() || com.aether.minions.hook.AetherChestsBridge.isAetherChest(targetBlock.getLocation())) {
            return;
        }
        if (!runtime.config().main().worldFilter().isWorldAllowed(targetBlock.getWorld().getName())) {
            runtime.config().messages().send(player, "minion.world-blocked");
            runtime.config().sounds().play(player, "error");
            return;
        }

        BlockPos targetPos = BlockPos.of(targetBlock.getLocation());
        if (runtime.actorIdAt(targetPos) != null) {
            runtime.config().messages().send(player, "minion.nearby-exists");
            runtime.config().sounds().play(player, "error");
            return;
        }
        double minDist = runtime.config().main().gameplay().minPlacementDistance();
        if (minDist > 0.0 && !player.hasPermission("aetherminions.bypass.limit")
            && runtime.hasMinionWithinDistance(targetPos, minDist)) {
            runtime.config().messages().send(player, "minion.too-close",
                MessageBundle.unparsed("min", String.valueOf(minDist)));
            runtime.config().sounds().play(player, "error");
            return;
        }

        JobSpec job = runtime.config().job(payload.jobId());
        if (job == null) {
            return;
        }

        boolean perJob = runtime.config().main().placeLimits().perJobTypeLimit();
        int currentCount = runtime.countOwnerMinions(player.getUniqueId(), perJob ? job.id() : null);
        int maxAllowed = runtime.limits().maxPlaceable(player);
        if (currentCount >= maxAllowed) {
            runtime.config().messages().send(player, "minion.limit-reached", MessageBundle.unparsed("max", String.valueOf(maxAllowed)));
            runtime.config().sounds().play(player, "error");
            return;
        }
        int maxChunk = runtime.limits().maxPerChunk(player);
        if (maxChunk != Integer.MAX_VALUE) {
            int chunkCount = runtime.countChunkMinions(new com.aether.runtime.spatial.ChunkKey(targetPos.world(), targetPos.chunkX(), targetPos.chunkZ()));
            if (chunkCount >= maxChunk) {
                runtime.config().messages().send(player, "minion.limit-chunk-reached", MessageBundle.unparsed("max", String.valueOf(maxChunk)));
                runtime.config().sounds().play(player, "error");
                return;
            }
        }
        int maxArea = runtime.limits().maxPerArea(player);
        if (maxArea != Integer.MAX_VALUE) {
            int radiusChunks = runtime.config().main().placeLimits().areaLimitRadiusChunks();
            int areaCount = runtime.countAreaMinions(targetPos.world(), targetPos.chunkX(), targetPos.chunkZ(), radiusChunks);
            if (areaCount >= maxArea) {
                runtime.config().messages().send(player, "minion.limit-area-reached", MessageBundle.unparsed("max", String.valueOf(maxArea)));
                runtime.config().sounds().play(player, "error");
                return;
            }
        }
        int maxRegion = runtime.limits().maxPerRegion(player);
        if (maxRegion != Integer.MAX_VALUE) {
            var regionId = runtime.regionQuotaService().resolveRegion(targetBlock.getLocation());
            if (regionId != null) {
                int regionCount = runtime.countRegionMinions(regionId, targetPos.world());
                if (regionCount >= maxRegion) {
                    runtime.config().messages().send(player, "minion.limit-region-reached", MessageBundle.unparsed("max", String.valueOf(maxRegion)));
                    runtime.config().sounds().play(player, "error");
                    return;
                }
            }
        }

        if (!runtime.protection().canPlace(player, targetBlock, targetBlock.getLocation())) {
            runtime.config().messages().send(player, "minion.protection-denied");
            runtime.config().sounds().play(player, "error");
            return;
        }

        MinionFacing facing = MinionFacing.fromYaw(player.getLocation().getYaw() + 180.0f);
        if (!runtime.placeNewMinion(player, payload, targetPos, facing)) {
            return;
        }

        if (player.getGameMode() != GameMode.CREATIVE) {
            if (inHand.getAmount() <= 1) {
                player.getInventory().setItem(hand, null);
            } else {
                ItemStack next = inHand.clone();
                next.setAmount(inHand.getAmount() - 1);
                player.getInventory().setItem(hand, next);
            }
        }

        String maxText = maxAllowed == Integer.MAX_VALUE
            ? runtime.config().messages().raw("ui-labels.infinity-text")
            : String.valueOf(maxAllowed);
        runtime.config().messages().send(
            player,
            "minion.placed",
            MessageBundle.unparsed("job", job.translatedName()),
            MessageBundle.unparsed("placed", String.valueOf(currentCount + 1)),
            MessageBundle.unparsed("max", maxText)
        );
        runtime.config().sounds().play(player, "minion-placed");
    }
}
