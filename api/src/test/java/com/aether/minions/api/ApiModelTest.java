package com.aether.minions.api;

import com.aether.minions.api.appearance.SkinSource;
import com.aether.runtime.spatial.BlockPos;
import com.aether.minions.api.model.FilterMode;
import com.aether.minions.api.model.MinionFacing;
import com.aether.minions.api.model.MinionSettings;
import com.aether.minions.api.model.MinionSnapshot;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ApiModelTest {

    @Test
    void blockPosChunkMathAndDistanceAreExact() {
        BlockPos p1 = new BlockPos("world", -17, 64, 33);
        BlockPos p2 = new BlockPos("world", -14, 68, 37);
        assertEquals(-2, p1.chunkX());
        assertEquals(2, p1.chunkZ());
        assertEquals(BlockPos.packChunkKey(-2, 2), p1.packedChunkKey());
        assertEquals(41.0, p1.distanceSquared(p2), 0.0001);
        assertTrue(p1.isSameWorld(new BlockPos("WORLD", 0, 0, 0)));
        assertFalse(p1.isSameWorld(new BlockPos("world_nether", 0, 0, 0)));
    }

    @Test
    void facingRotatesClockwiseAndMapsYaw() {
        MinionFacing facing = MinionFacing.NORTH;
        facing = facing.rotateClockwise();
        assertEquals(MinionFacing.EAST, facing);
        facing = facing.rotateClockwise();
        assertEquals(MinionFacing.SOUTH, facing);
        facing = facing.rotateClockwise();
        assertEquals(MinionFacing.WEST, facing);
        facing = facing.rotateClockwise();
        assertEquals(MinionFacing.NORTH, facing);

        assertEquals(MinionFacing.SOUTH, MinionFacing.fromYaw(0f));
        assertEquals(MinionFacing.NORTH, MinionFacing.fromYaw(180f));
        assertEquals(MinionFacing.EAST, MinionFacing.fromYaw(-90f));
        assertEquals(MinionFacing.WEST, MinionFacing.fromYaw(90f));
    }

    @Test
    void filterModeAndSkinSourceParseVariantsCorrectly() {
        assertTrue(FilterMode.WHITE_LIST.allows(true));
        assertFalse(FilterMode.WHITE_LIST.allows(false));
        assertFalse(FilterMode.BLACK_LIST.allows(true));
        assertTrue(FilterMode.BLACK_LIST.allows(false));

        assertSame(SkinSource.MIRROR, SkinSource.parse("mirror"));
        assertSame(SkinSource.MIRROR, SkinSource.parse("owner"));
        assertInstanceOf(SkinSource.Named.class, SkinSource.parse("Notch"));
        assertInstanceOf(SkinSource.Named.class, SkinSource.parse("https://textures.minecraft.net/abc"));

        SkinSource tex = SkinSource.parse("base64:eyJ0ZXh0dXJlcyI6fQ==|sig123");
        assertInstanceOf(SkinSource.Texture.class, tex);
        SkinSource.Texture t = (SkinSource.Texture) tex;
        assertEquals("eyJ0ZXh0dXJlcyI6fQ==", t.value());
        assertEquals("sig123", t.signature());
    }

    @Test
    void minionSettingsAndSnapshotAreImmutable() {
        UUID id = UUID.randomUUID();
        UUID owner = UUID.randomUUID();
        UUID trusted = UUID.randomUUID();
        MinionSettings s = MinionSettings.DEFAULTS.withWorking(false).withSelectedParticle("HEART");
        assertFalse(s.working());
        assertEquals("HEART", s.selectedParticle());

        MinionSnapshot snap = new MinionSnapshot(
            id, owner, "Steve", "miner", "测试矿工",
            new BlockPos("world", 10, 64, -5), MinionFacing.NORTH,
            2, 42L, 15, 80, 140, "cyber-knight",
            Set.of(trusted), null, s, List.of(), 256, 0, 3L
        );
        assertTrue(snap.isTrustedOrOwner(owner));
        assertTrue(snap.isTrustedOrOwner(trusted));
        assertFalse(snap.isTrustedOrOwner(UUID.randomUUID()));
        assertEquals(256, snap.freeStorageSpace());
    }
}
