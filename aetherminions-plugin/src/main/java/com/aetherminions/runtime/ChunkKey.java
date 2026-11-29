package com.aetherminions.runtime;

import com.aetherminions.api.model.BlockPos;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;

import java.util.Locale;

/**
 * Immutable chunk coordinate key without holding strong World references, aligned with AetherChests.
 */
public record ChunkKey(String worldName, int chunkX, int chunkZ) {

    public ChunkKey {
        worldName = worldName.toLowerCase(Locale.ROOT);
    }

    public static ChunkKey of(BlockPos pos) {
        return new ChunkKey(pos.world(), pos.chunkX(), pos.chunkZ());
    }

    public static ChunkKey of(Chunk chunk) {
        return new ChunkKey(chunk.getWorld().getName(), chunk.getX(), chunk.getZ());
    }

    public static ChunkKey of(Location location) {
        World world = location.getWorld();
        if (world == null) {
            throw new IllegalArgumentException("Location world cannot be null");
        }
        return new ChunkKey(world.getName(), location.getBlockX() >> 4, location.getBlockZ() >> 4);
    }
}
