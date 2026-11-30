package com.aether.minions.job;

import com.aether.minions.actor.MinionActor;
import com.aether.minions.api.model.BlockPos;
import com.aether.minions.api.model.MinionLogEntry;
import com.aether.minions.appearance.ItemFactory;
import com.aether.minions.appearance.SkinService;
import com.aether.minions.config.PluginConfig;
import com.aether.protection.ProtectionService;
import com.aether.hook.economy.VaultEconomyBridge;
import com.aether.minions.hook.WorthService;
import com.aether.minions.packet.MinionSceneNode;
import com.aether.packet.PacketDispatcher;
import com.aether.minions.packet.PacketInteractionRouter;
import com.aether.minions.packet.StaticMinionSpatialIndex;
import com.aether.runtime.spatial.LoadedChunkRegistry;
import com.aether.minions.runtime.OnlineOwnerRegistry;
import com.aether.minions.runtime.RegionWorkDispatcher;
import com.aether.minions.runtime.WorkerShard;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.event.Event;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * Decoupled runtime services port injected into {@link MinionActor} and {@link JobStrategy}
 * so actors remain deterministic and unit-testable without live Bukkit/PacketEvents servers.
 */
public interface JobServices {

    @Nullable Plugin plugin();

    PluginConfig config();

    @Nullable RegionWorkDispatcher regionDispatcher();

    @Nullable ProtectionService protection();

    WorthService worth();

    VaultEconomyBridge economy();

    @Nullable StaticMinionSpatialIndex spatialIndex();

    @Nullable PacketDispatcher packetDispatcher();

    @Nullable PacketInteractionRouter interactionRouter();

    @Nullable SkinService skinService();

    @Nullable ItemFactory itemFactory();

    OnlineOwnerRegistry onlineOwners();

    LoadedChunkRegistry loadedChunks();

    default boolean isOwnerOnline(UUID ownerId) {
        return onlineOwners().isOnline(ownerId);
    }

    default boolean hasHologramViewers(UUID minionId) {
        StaticMinionSpatialIndex idx = spatialIndex();
        return idx == null || idx.hasHologramViewers(minionId);
    }

    default boolean isChunkLoaded(BlockPos pos) {
        return loadedChunks().isLoaded(pos.world(), pos.chunkX(), pos.chunkZ());
    }

    void emitParticles(UUID minionId, @Nullable String particleName, List<BlockPos> points, int count);

    void refreshHologramViewers(MinionSceneNode node);

    void syncModelReplacement(MinionSceneNode node, int oldPrimaryId, @Nullable WorkerShard shard);

    default void syncAlertIconToggle(MinionSceneNode node) {
    }

    void syncHologramToggle(MinionSceneNode node);

    void sendNodeUpdatePackets(UUID minionId, List<PacketWrapper<?>> packets);

    void dispatchEvent(Event event);

    void appendLog(MinionLogEntry entry);

    void markDirty(UUID minionId);

    void notifyOwner(UUID ownerId, String messageKey, TagResolver... resolvers);

    Collection<MinionActor> worldMinions(String worldName);

    void deliverFeedPulse(MinionActor target, UUID sourceMinionId, int hungerAmount);

    default @Nullable com.aether.minions.runtime.SellNotifierService sellNotifier() {
        return null;
    }
}
