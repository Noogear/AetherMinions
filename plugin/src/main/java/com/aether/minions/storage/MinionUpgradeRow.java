package com.aether.minions.storage;

import com.aether.database.annotation.*;
import java.util.UUID;

@Table("upgrades")
record MinionUpgradeRow(
        @Id @ForeignKey(target = MinionRow.class, onDelete = FkAction.CASCADE) UUID minionId,
        @Id int slotIndex,
        @Column(length = 64) String moduleId,
        @Column(blob = BlobSize.LONG) byte[] itemBytes,
        long expireAt
) {}
