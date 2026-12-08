package com.aether.minions.storage;

import com.aether.database.annotation.*;
import java.util.UUID;

@Table(value = "trusted", withoutRowId = true)
record MinionTrustedRow(
        @Id @ForeignKey(target = MinionRow.class, onDelete = FkAction.CASCADE) UUID minionId,
        @Id UUID playerId
) {}
