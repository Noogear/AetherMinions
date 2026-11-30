package com.aether.minions.api.model;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/**
 * Immutable block-aligned world coordinate with Folia/chunk key helpers.
 */
public record BlockPos(String world, int x, int y, int z) {

    public BlockPos {
        Objects.requireNonNull(world, "world");
    }

    public static BlockPos of(Location location) {
        World w = Objects.requireNonNull(location.getWorld(), "location.getWorld()");
        return new BlockPos(w.getName(), location.getBlockX(), location.getBlockY(), location.getBlockZ());
    }

    public int chunkX() {
        return x >> 4;
    }

    public int chunkZ() {
        return z >> 4;
    }

    public long chunkKey() {
        return packChunkKey(chunkX(), chunkZ());
    }

    public static long packChunkKey(int chunkX, int chunkZ) {
        return ((long) chunkX << 32) | (chunkZ & 0xFFFFFFFFL);
    }

    public double centerX() {
        return x + 0.5;
    }

    public double centerZ() {
        return z + 0.5;
    }

    public long distanceSquared(BlockPos other) {
        long dx = (long) x - other.x;
        long dy = (long) y - other.y;
        long dz = (long) z - other.z;
        return dx * dx + dy * dy + dz * dz;
    }

    public double distance(BlockPos other) {
        return Math.sqrt(distanceSquared(other));
    }

    public @Nullable Location toBlockLocation() {
        World resolved = Bukkit.getWorld(world);
        return resolved == null ? null : new Location(resolved, x, y, z);
    }

    public @Nullable Location toCenterLocation() {
        World resolved = Bukkit.getWorld(world);
        return resolved == null ? null : new Location(resolved, x + 0.5, y, z + 0.5);
    }

    public boolean isSameWorld(BlockPos other) {
        return world.equalsIgnoreCase(other.world);
    }
}
