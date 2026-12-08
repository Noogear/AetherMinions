package com.aether.minions.storage;

import com.aether.database.annotation.*;
import java.util.UUID;

@Table("storage")
record MinionStorageRow(
        @Id UUID entryId,
        @Index @ForeignKey(target = MinionRow.class, onDelete = FkAction.CASCADE) UUID minionId,
        @Column(blob = BlobSize.LONG) byte[] itemBytes,
        int amount,
        boolean recoveryEscrow,
        boolean reviewRequired
) {}
