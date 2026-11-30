package com.aether.minions.api.model;

import org.bukkit.block.BlockFace;

/**
 * Cardinal facing direction for stationary minions with exact client yaw and block step vectors.
 */
public enum MinionFacing {
    NORTH(180.0f, 0, -1, BlockFace.NORTH),
    EAST(-90.0f, 1, 0, BlockFace.EAST),
    SOUTH(0.0f, 0, 1, BlockFace.SOUTH),
    WEST(90.0f, -1, 0, BlockFace.WEST);

    private final float yaw;
    private final int stepX;
    private final int stepZ;
    private final BlockFace blockFace;

    MinionFacing(float yaw, int stepX, int stepZ, BlockFace blockFace) {
        this.yaw = yaw;
        this.stepX = stepX;
        this.stepZ = stepZ;
        this.blockFace = blockFace;
    }

    public float yaw() {
        return yaw;
    }

    public int stepX() {
        return stepX;
    }

    public int stepZ() {
        return stepZ;
    }

    public BlockFace blockFace() {
        return blockFace;
    }

    public MinionFacing rotateClockwise() {
        return switch (this) {
            case NORTH -> EAST;
            case EAST -> SOUTH;
            case SOUTH -> WEST;
            case WEST -> NORTH;
        };
    }

    public static MinionFacing fromYaw(float yaw) {
        float normalized = ((yaw % 360.0f) + 360.0f) % 360.0f;
        if (normalized >= 315.0f || normalized < 45.0f) {
            return SOUTH;
        }
        if (normalized < 135.0f) {
            return WEST;
        }
        if (normalized < 225.0f) {
            return NORTH;
        }
        return EAST;
    }
}
