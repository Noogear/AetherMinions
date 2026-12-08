package com.aether.minions.storage;

import com.aether.database.annotation.*;
import com.aether.minions.api.model.MinionLogEntry;
import com.aether.minions.api.model.MinionLogType;
import org.jetbrains.annotations.Nullable;
import java.util.UUID;

@Table("logs")
@Index(name = "owner_time", columns = {"owner_id", "created_at DESC"})
record MinionLogRow(
        @Id(autoIncrement = true) long id,
        UUID minionId,
        UUID ownerId,
        UUID actorId,
        @Column(length = 32) String actorName,
        MinionLogType logType,
        @Nullable String detail,
        long createdAt
) {
    static MinionLogRow from(MinionLogEntry entry) {
        return new MinionLogRow(0, entry.minionId(), entry.ownerId(), entry.actorId(),
                entry.actorName(), entry.logType(), entry.detail(), entry.timestampMs());
    }

    MinionLogEntry toDomain() {
        return new MinionLogEntry(minionId, ownerId, actorId, actorName, logType, detail, createdAt);
    }
}
