package com.aether.minions.storage;

import com.aether.database.annotation.BlobSize;
import com.aether.database.annotation.Column;
import com.aether.database.annotation.Embedded;
import com.aether.database.annotation.Id;
import com.aether.database.annotation.Index;
import com.aether.database.annotation.Table;
import com.aether.minions.api.model.MinionFacing;
import com.aether.minions.api.model.MinionSettings;
import com.aether.runtime.spatial.BlockPos;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

@Table("minions")
@Index(name = "world_pos", columns = {"world", "x", "z"})
record MinionRow(
        @Id UUID uuid,
        @Index @Column(updatable = false) UUID ownerId,
        @Column(length = 32) String ownerName,
        @Column(length = 64) String jobId,
        @Column(length = 128) String customName,
        @Embedded BlockPos position,
        MinionFacing facing,
        int level,
        long stats,
        int exp,
        int hunger,
        @Nullable @Column(length = 64) String skinId,
        @Nullable @Embedded(prefix = "chest_") BlockPos linkedChest,
        @Embedded MinionSettings settings,
        @Nullable @Column(blob = BlobSize.LONG) byte[] customTool,
        long lastWorkAt
) {
    static MinionRow from(MinionStorage.StoredMinion m) {
        return new MinionRow(m.id(), m.ownerId(), m.ownerName(), m.jobId(), m.customName(), m.position(), m.facing(),
                m.level(), m.stats(), m.exp(), m.hunger(), m.skinId(), m.linkedChest(), m.settings(),
                m.customToolBytes(), m.lastWorkAt());
    }
}
