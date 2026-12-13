package com.aether.minions.runtime;

import com.aether.loop.ShardedEventLoop;
import com.aether.minions.actor.MinionActor;
import com.aether.minions.storage.MinionStorage.StoredMinion;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

final class MinionSnapshots {
    private MinionSnapshots() {}

    static CompletableFuture<List<StoredMinion>> capture(Map<UUID, MinionActor> actors, Map<UUID, Integer> masks) {
        var groups = new HashMap<ShardedEventLoop, List<MinionActor>>();
        masks.keySet().forEach(id -> {
            MinionActor actor = actors.get(id);
            if (actor != null) groups.computeIfAbsent(actor.shard(), _ -> new ArrayList<>()).add(actor);
        });
        var tasks = new ArrayList<CompletableFuture<List<StoredMinion>>>(groups.size());
        groups.forEach((shard, group) -> tasks.add(CompletableFuture.supplyAsync(() -> {
            List<StoredMinion> snapshots = new ArrayList<>(group.size());
            for (var actor : group) {
                if (actors.get(actor.id()) == actor) snapshots.add(actor.toStoredMinion(masks.get(actor.id())));
            }
            return snapshots;
        }, shard::execute).orTimeout(5, TimeUnit.SECONDS)));
        return CompletableFuture.allOf(tasks.toArray(CompletableFuture[]::new)).thenApply(_ -> {
            List<StoredMinion> rows = new ArrayList<>(masks.size());
            for (var task : tasks) rows.addAll(task.join());
            return rows;
        });
    }
}
