package com.aetherminions.job;

import com.aetherminions.actor.MinionActor;
import com.aetherminions.api.model.BlockPos;
import com.aetherminions.api.model.MinionLogEntry;
import com.aetherminions.appearance.ItemFactory;
import com.aetherminions.appearance.SkinService;
import com.aetherminions.config.PluginConfig;
import com.aether.protection.ProtectionService;
import com.aether.hook.economy.VaultEconomyBridge;
import com.aetherminions.integration.WorthService;
import com.aetherminions.packet.MinionSceneNode;
import com.aether.packet.PacketDispatcher;
import com.aetherminions.packet.PacketInteractionRouter;
import com.aetherminions.packet.StaticMinionSpatialIndex;
import com.aether.runtime.spatial.LoadedChunkRegistry;
import com.aetherminions.runtime.OnlineOwnerRegistry;
import com.aetherminions.runtime.RegionWorkDispatcher;
import com.aetherminions.runtime.WorkerShard;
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

    default @Nullable com.aetherminions.runtime.SellNotifierService sellNotifier() {
        return null;
    }
}
