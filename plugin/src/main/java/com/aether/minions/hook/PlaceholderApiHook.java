package com.aether.minions.hook;

import com.aether.runtime.spatial.BlockPos;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.runtime.MinionRuntime;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * PlaceholderAPI expansion exposing player quotas, minion counts, aggregate stats,
 * nearest minion telemetry, and indexed {@code minion_<n>_*} fields.
 */
public final class PlaceholderApiHook extends PlaceholderExpansion {

    private static final Comparator<MinionSnapshot> INDEXED_ORDER = Comparator
        .comparing(MinionSnapshot::jobId)
        .thenComparing(MinionSnapshot::displayName)
        .thenComparing(MinionSnapshot::id);

    private final MinionRuntime runtime;

    public PlaceholderApiHook(MinionRuntime runtime) {
        this.runtime = runtime;
    }

    @Override
    public @NotNull String getIdentifier() {
        return "aetherminions";
    }

    @Override
    public @NotNull String getAuthor() {
        return "AetherMinions";
    }

    @Override
    public @NotNull String getVersion() {
        return runtime.plugin().getPluginMeta().getVersion();
    }

    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public @Nullable String onRequest(@Nullable OfflinePlayer offlinePlayer, @NotNull String params) {
        if (offlinePlayer == null) {
            return "";
        }
        String key = params.toLowerCase(Locale.ROOT);
        List<MinionSnapshot> owned = runtime.snapshotsByOwner(offlinePlayer.getUniqueId());

        if ("total_count".equals(key)) {
            return String.valueOf(owned.size());
        }
        if ("total_stats".equals(key)) {
            long sum = 0L;
            for (MinionSnapshot s : owned) {
                sum += s.stats();
            }
            return String.valueOf(sum);
        }
        if ("total_stored".equals(key)) {
            int sum = 0;
            for (MinionSnapshot s : owned) {
                sum += s.totalStoredItems();
            }
            return String.valueOf(sum);
        }
        if ("limit".equals(key)) {
            return offlinePlayer.getPlayer() != null
                ? formatLimit(runtime.limits().maxPlaceable(offlinePlayer.getPlayer()))
                : "1";
        }
        if ("remaining_limit".equals(key)) {
            if (offlinePlayer.getPlayer() == null) {
                return "0";
            }
            int max = runtime.limits().maxPlaceable(offlinePlayer.getPlayer());
            if (max == Integer.MAX_VALUE) {
                return runtime.config().messages().raw("ui-labels.infinity-text");
            }
            return String.valueOf(Math.max(0, max - owned.size()));
        }
        if (key.startsWith("count_")) {
            String job = key.substring("count_".length());
            return String.valueOf(runtime.countOwnerMinions(offlinePlayer.getUniqueId(), job));
        }

        if (key.startsWith("minion_")) {
            String rest = key.substring("minion_".length());
            int sep = rest.indexOf('_');
            if (sep > 0 && sep + 1 < rest.length()) {
                try {
                    int index = Integer.parseInt(rest.substring(0, sep));
                    String field = rest.substring(sep + 1);
                    if (index >= 1 && index <= owned.size()) {
                        List<MinionSnapshot> sorted = new ArrayList<>(owned);
                        sorted.sort(INDEXED_ORDER);
                        return resolveSnapshotField(sorted.get(index - 1), field);
                    }
                    return emptySentinel();
                } catch (NumberFormatException ignored) {
                }
            }
        }

        if (key.startsWith("nearest_") && offlinePlayer instanceof Player online) {
            MinionSnapshot nearest = findNearest(owned, BlockPos.of(online.getLocation()));
            if (nearest == null) {
                return emptySentinel();
            }
            return resolveSnapshotField(nearest, key.substring("nearest_".length()));
        }
        return null;
    }

    public @Nullable String resolveSnapshotField(MinionSnapshot snap, String field) {
        return switch (field) {
            case "name" -> snap.displayName();
            case "job", "job_id" -> {
                var job = runtime.config().job(snap.jobId());
                yield "job".equals(field) && job != null ? job.translatedName() : snap.jobId();
            }
            case "level" -> String.valueOf(snap.level());
            case "hunger" -> String.valueOf(snap.hunger());
            case "max_hunger" -> String.valueOf(snap.maxHunger());
            case "stats" -> String.valueOf(snap.stats());
            case "recent_sales" -> {
                var a = runtime.actor(snap.id());
                yield a != null ? runtime.config().main().gameplay().formatMoney(a.recentSalesRevenue()) : "0";
            }
            case "recent_items" -> {
                var a = runtime.actor(snap.id());
                yield a != null ? String.valueOf(a.recentSalesItems()) : "0";
            }
            case "exp" -> String.valueOf(snap.exp());
            case "items" -> String.valueOf(snap.totalStoredItems());
            case "max_items" -> String.valueOf(snap.maxStorageItems());
            case "working" -> {
                String k = snap.settings().working() ? "ui-labels.papi-true" : "ui-labels.papi-false";
                String v = runtime.config().messages().raw(k);
                yield v.isEmpty() ? String.valueOf(snap.settings().working()) : v;
            }
            case "world" -> snap.position().world();
            case "x" -> String.valueOf(snap.position().x());
            case "y" -> String.valueOf(snap.position().y());
            case "z" -> String.valueOf(snap.position().z());
            case "chest" -> snap.linkedChest() != null
                ? snap.linkedChest().x() + "," + snap.linkedChest().y() + "," + snap.linkedChest().z()
                : emptySentinel();
            default -> null;
        };
    }

    private String emptySentinel() {
        String s = runtime.config().messages().raw("ui-labels.papi-empty");
        return s.isEmpty() ? "-" : s;
    }

    private String formatLimit(int max) {
        return max == Integer.MAX_VALUE
            ? runtime.config().messages().raw("ui-labels.infinity-text")
            : String.valueOf(max);
    }

    private static @Nullable MinionSnapshot findNearest(List<MinionSnapshot> owned, BlockPos origin) {
        MinionSnapshot best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (MinionSnapshot s : owned) {
            if (!s.position().isSameWorld(origin)) {
                continue;
            }
            double distSq = s.position().distanceSquared(origin);
            if (distSq < bestDistSq) {
                bestDistSq = distSq;
                best = s;
            }
        }
        return best;
    }
}
