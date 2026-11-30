package com.aether.minions.packet;

import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientInteractEntity;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Lock-free Netty {@code INTERACT_ENTITY} packet interceptor with O(1) virtual entity ID lookup,
 * per-(player, minion) click debounce, and Folia {@link Player#getScheduler()} thread dispatch.
 */
public final class PacketInteractionRouter extends PacketListenerAbstract {

    @FunctionalInterface
    public interface ClickDispatcher {
        void onMinionClick(Player player, UUID minionId, boolean sneak, WrapperPlayClientInteractEntity.InteractAction action);
    }

    private final Plugin plugin;
    private final ClickDispatcher clickDispatcher;
    private final ConcurrentHashMap<Integer, UUID> entityToMinion = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<DebounceKey, Long> lastClickNanos = new ConcurrentHashMap<>();
    private final AtomicInteger debounceTicks = new AtomicInteger(0);
    private volatile long debounceNanos;

    public PacketInteractionRouter(Plugin plugin, long debounceMs, ClickDispatcher clickDispatcher) {
        super(PacketListenerPriority.NORMAL);
        this.plugin = plugin;
        this.debounceNanos = Math.max(50L, debounceMs) * 1_000_000L;
        this.clickDispatcher = clickDispatcher;
    }

    public void setDebounceMs(long debounceMs) {
        this.debounceNanos = Math.max(50L, debounceMs) * 1_000_000L;
    }

    public void registerEntity(int entityId, UUID minionId) {
        entityToMinion.put(entityId, minionId);
    }

    public void registerAll(UUID minionId, int... entityIds) {
        for (int id : entityIds) {
            entityToMinion.put(id, minionId);
        }
    }

    public void unregisterEntity(int entityId) {
        entityToMinion.remove(entityId);
    }

    public void unregisterAll(int... entityIds) {
        for (int id : entityIds) {
            entityToMinion.remove(id);
        }
    }

    public void clearPlayerDebounce(UUID playerId) {
        lastClickNanos.keySet().removeIf(k -> k.playerId.equals(playerId));
    }

    public void clearAll() {
        entityToMinion.clear();
        lastClickNanos.clear();
    }

    @Override
    public void onPacketReceive(PacketReceiveEvent event) {
        if (event.getPacketType() != PacketType.Play.Client.INTERACT_ENTITY) {
            return;
        }
        WrapperPlayClientInteractEntity wrapper = new WrapperPlayClientInteractEntity(event);
        UUID minionId = entityToMinion.get(wrapper.getEntityId());
        if (minionId == null) {
            return;
        }

        // Virtual entity ID never exists server-side; cancel immediately so server never logs unknown entity
        event.setCancelled(true);

        Object playerObj = event.getPlayer();
        if (!(playerObj instanceof Player player)) {
            return;
        }

        UUID playerId = player.getUniqueId();
        long now = System.nanoTime();
        DebounceKey key = new DebounceKey(playerId, minionId);
        Long prev = lastClickNanos.get(key);
        if (prev != null && (now - prev) < debounceNanos) {
            return;
        }
        lastClickNanos.put(key, now);

        if ((debounceTicks.incrementAndGet() & 255) == 0 && lastClickNanos.size() > 512) {
            long staleCutoff = now - Math.max(5_000_000_000L, debounceNanos * 4L);
            lastClickNanos.entrySet().removeIf(e -> e.getValue() < staleCutoff);
        }

        WrapperPlayClientInteractEntity.InteractAction action = wrapper.getAction();
        boolean sneaking = wrapper.isSneaking().orElse(false);

        if (Bukkit.getServer() != null && plugin.isEnabled()) {
            player.getScheduler().run(plugin, ignored -> {
                if (player.isOnline()) {
                    clickDispatcher.onMinionClick(player, minionId, sneaking, action);
                }
            }, null);
        }
    }

    private record DebounceKey(UUID playerId, UUID minionId) {
    }
}
