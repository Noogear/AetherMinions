package com.aether.minions.packet;

import com.aether.packet.PacketDispatcher;

import com.aether.minions.api.model.BlockPos;
import com.github.retrooper.packetevents.protocol.particle.Particle;
import com.github.retrooper.packetevents.protocol.particle.type.ParticleType;
import com.github.retrooper.packetevents.protocol.particle.type.ParticleTypes;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3f;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerParticle;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Pure-packet particle fan-out using PacketEvents {@link WrapperPlayServerParticle} and
 * {@link PacketDispatcher} zero-copy version-bucketed broadcast (zero server world particle calls).
 */
public final class ParticleEmitter {

    private static final Vector3f ZERO_OFFSET = new Vector3f(0.15f, 0.15f, 0.15f);
    private final PacketDispatcher dispatcher;
    private final ConcurrentHashMap<String, ParticleType<?>> typeCache = new ConcurrentHashMap<>();

    public ParticleEmitter(PacketDispatcher dispatcher) {
        this.dispatcher = dispatcher;
    }

    public @Nullable ParticleType<?> resolveParticleType(@Nullable String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        String key = name.trim().toLowerCase(Locale.ROOT);
        ParticleType<?> cached = typeCache.get(key);
        if (cached != null) {
            return cached;
        }
        String namespaced = key.indexOf(':') >= 0 ? key : "minecraft:" + key;
        ParticleType<?> resolved = ParticleTypes.getByName(namespaced);
        if (resolved == null) {
            try {
                org.bukkit.Particle bukkit = org.bukkit.Particle.valueOf(name.trim().toUpperCase(Locale.ROOT));
                resolved = SpigotConversionUtil.fromBukkitParticle(bukkit);
            } catch (IllegalArgumentException ignored) {
                resolved = null;
            }
        }
        if (resolved != null) {
            typeCache.putIfAbsent(key, resolved);
        }
        return resolved;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    public void emitAtBlocks(Collection<User> viewers, @Nullable String particleName, List<BlockPos> points, int count) {
        if (viewers.isEmpty() || points.isEmpty()) {
            return;
        }
        ParticleType<?> type = resolveParticleType(particleName);
        if (type == null) {
            return;
        }
        Particle particle = new Particle(type);
        int amount = Math.max(1, count);
        if (points.size() == 1) {
            BlockPos p = points.get(0);
            PacketWrapper<?> packet = new WrapperPlayServerParticle(
                particle,
                false,
                new Vector3d(p.centerX(), p.y() + 1.0, p.centerZ()),
                ZERO_OFFSET,
                0.02f,
                amount
            );
            dispatcher.broadcastSharedPacket(viewers, packet);
            return;
        }

        List<PacketWrapper<?>> batch = new ArrayList<>(points.size());
        for (int i = 0, size = points.size(); i < size; i++) {
            BlockPos p = points.get(i);
            batch.add(new WrapperPlayServerParticle(
                particle,
                false,
                new Vector3d(p.centerX(), p.y() + 1.0, p.centerZ()),
                ZERO_OFFSET,
                0.02f,
                amount
            ));
        }
        dispatcher.broadcastSharedBatch(viewers, batch);
    }
}
