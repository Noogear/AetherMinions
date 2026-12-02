package com.aether.minions.gui;

import com.aether.common.format.NumberFormatUtil;
import com.aether.gui.menu.EntryData;
import com.aether.gui.menu.MenuDataSource;
import com.aether.gui.menu.MenuModule;
import com.aether.gui.menu.MenuRegistry;
import com.aether.item.GuiItems;
import com.aether.minions.api.model.MinionLogEntry;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.api.model.MinionStorageEntry;
import com.aether.minions.config.JobSpec;
import com.aether.minions.config.SkinsConfig;
import com.aether.minions.runtime.MinionRuntime;
import net.momirealms.sparrow.ui.state.MutableSignal;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.inventory.ItemStack;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Declarative {@link MenuModule} registering all AetherMinions {@link MenuDataSource} providers.
 */
final class MinionMenuDataSources implements MenuModule {

    static final List<String> SOURCE_IDS = List.of(
        "minions:mine", "minions:admin", "minions:shop", "minions:storage",
        "minions:trusted", "minions:skins", "minions:particles", "minions:logs"
    );

    static final List<String> PRESET_PARTICLES = List.of(
        "HAPPY_VILLAGER", "FLAME", "SOUL_FIRE_FLAME", "HEART", "END_ROD",
        "ENCHANT", "CHERRY_LEAVES", "CLOUD", "WAX_ON", "ELECTRIC_SPARK",
        "TOTEM_OF_UNDYING", "DRAGON_BREATH"
    );

    private static final DateTimeFormatter LOG_TIME_FORMAT =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());

    private final MinionRuntime runtime;

    MinionMenuDataSources(MinionRuntime runtime) {
        this.runtime = runtime;
    }

    @Override
    public void register(MenuRegistry registry) {
        registry.registerDataSource("minions:mine", MenuDataSource.<MinionSnapshot>ofList(
            (viewer, session) -> {
                List<MinionSnapshot> mine = new ArrayList<>(runtime.snapshotsByOwner(viewer.getUniqueId()));
                mine.sort(Comparator.comparing(MinionSnapshot::jobId).thenComparing(MinionSnapshot::displayName));
                return mine;
            },
            (viewer, session, snap) -> {
                EntryData.Builder b = EntryData.builder(session)
                    .skullOwner(Bukkit.getOfflinePlayer(snap.ownerId()))
                    .attr(MenuSupport.MINION_ID, snap.id());
                MenuSupport.populateSnapshotEntry(runtime, viewer.locale(), snap, b);
                return b.build();
            }
        ));

        registry.registerDataSource("minions:admin", MenuDataSource.<MinionSnapshot>ofList(
            (viewer, session) -> {
                UUID targetOwner = session.get(MenuSupport.ADMIN_TARGET_ID);
                List<MinionSnapshot> all = new ArrayList<>(
                    targetOwner != null ? runtime.snapshotsByOwner(targetOwner) : runtime.allSnapshots()
                );
                all.sort(Comparator.comparing(MinionSnapshot::ownerName).thenComparing(MinionSnapshot::jobId));
                return all;
            },
            (viewer, session, snap) -> {
                EntryData.Builder b = EntryData.builder(session)
                    .skullOwner(Bukkit.getOfflinePlayer(snap.ownerId()))
                    .attr(MenuSupport.MINION_ID, snap.id());
                MenuSupport.populateSnapshotEntry(runtime, viewer.locale(), snap, b);
                return b.build();
            }
        ));

        registry.registerDataSource("minions:shop", MenuDataSource.<JobSpec>ofList(
            (viewer, session) -> runtime.config().jobs().values().stream().filter(JobSpec::showOnShop).toList(),
            (viewer, session, job) -> {
                String overrideMat = job.placeItemOverride() != null ? job.placeItemOverride().material() : null;
                String fmt = runtime.config().main().gameplay().numberFormat();
                return EntryData.builder(session)
                    .iconOverride(overrideMat != null && !overrideMat.isBlank() ? overrideMat : "PLAYER_HEAD")
                    .skullOwner(viewer)
                    .attr(MenuSupport.SHOP_JOB, job)
                    .var("job_id", job.id())
                    .var("job_name", job.translatedName())
                    .var("price", NumberFormatUtil.formatPattern(job.shopPrice(), fmt))
                    .var("max_level", job.maxLevel())
                    .var("model_type", job.modelType().name())
                    .build();
            }
        ));

        registry.registerDataSource("minions:storage", MenuDataSource.<MinionStorageEntry>ofSignal(
            (viewer, session) -> {
                MutableSignal<MinionSnapshot> sig = session.require(MenuSupport.MINION_SIGNAL);
                return sig.map(MinionSnapshot::storage);
            },
            (viewer, session, entry) -> {
                ItemStack proto = entry.prototype().clone();
                proto.setAmount(Math.min(64, Math.max(1, entry.amount())));
                return EntryData.builder(session)
                    .prototype(proto)
                    .attr(MenuSupport.STORAGE_ENTRY, entry)
                    .var("amount", entry.amount())
                    .build();
            }
        ));

        registry.registerDataSource("minions:trusted", MenuDataSource.<UUID>ofSignal(
            (viewer, session) -> {
                MutableSignal<MinionSnapshot> sig = session.require(MenuSupport.MINION_SIGNAL);
                return sig.map(s -> List.copyOf(s.trustedPlayers()));
            },
            (viewer, session, uuid) -> {
                OfflinePlayer target = Bukkit.getOfflinePlayer(uuid);
                String name = target.getName() != null
                    ? target.getName()
                    : runtime.config().messages().raw(viewer.locale(), "ui-labels.unknown-player");
                return EntryData.builder(session)
                    .skullOwner(target)
                    .attr(MenuSupport.TRUSTED_ID, uuid)
                    .attr(MenuSupport.TRUSTED_NAME, name)
                    .var("target", name)
                    .var("uuid", uuid.toString())
                    .build();
            }
        ));

        registry.registerDataSource("minions:skins", MenuDataSource.<Map.Entry<String, SkinsConfig.SkinEntry>>ofList(
            (viewer, session) -> List.copyOf(runtime.config().skinEntries().entrySet()),
            (viewer, session, entry) -> {
                String skinId = entry.getKey();
                SkinsConfig.SkinEntry skin = entry.getValue();
                boolean unlocked = runtime.limits().hasPermission(viewer, skin.permission());
                ItemStack proto = GuiItems.fromSpec(skin.icon(), Material.ARMOR_STAND, null, List.of(), false, viewer);
                String statusLbl = runtime.config().messages().raw(
                    viewer.locale(), unlocked ? "ui-labels.skin-unlocked" : "ui-labels.skin-locked"
                );
                return EntryData.builder(session)
                    .prototype(proto)
                    .attr(MenuSupport.SKIN_ID, skinId)
                    .attr(MenuSupport.SKIN_ENTRY, skin)
                    .attr(MenuSupport.SKIN_UNLOCKED, unlocked)
                    .parsedVar("skin", skin.displayName())
                    .parsedVar("skin_name", skin.displayName())
                    .var("skin_id", skinId)
                    .var("model", skin.modelType().name())
                    .var("status", statusLbl)
                    .build();
            }
        ));

        registry.registerDataSource("minions:particles", MenuDataSource.<String>ofList(
            (viewer, session) -> PRESET_PARTICLES,
            (viewer, session, particleName) -> EntryData.builder(session)
                .attr(MenuSupport.PARTICLE_NAME, particleName)
                .var("particle", particleName)
                .build()
        ));

        registry.registerDataSource("minions:logs", MenuDataSource.<MinionLogEntry>ofAsync(
            (viewer, session) -> runtime.ioExecutor(),
            (viewer, session, pageIndex, pageSize) -> {
                boolean allServer = Boolean.TRUE.equals(session.get(MenuSupport.LOGS_ALL_SERVER));
                return allServer
                    ? runtime.storage().queryAllLogsSync(pageIndex, pageSize)
                    : runtime.storage().queryLogsByOwnerSync(viewer.getUniqueId(), pageIndex, pageSize);
            },
            (viewer, session) -> {
                boolean allServer = Boolean.TRUE.equals(session.get(MenuSupport.LOGS_ALL_SERVER));
                return allServer
                    ? runtime.storage().countAllLogsSync()
                    : runtime.storage().countLogsByOwnerSync(viewer.getUniqueId());
            },
            true,
            (viewer, session, log) -> EntryData.builder(session)
                .skullOwner(log.actorId() != null ? Bukkit.getOfflinePlayer(log.actorId()) : null)
                .var("type", log.logType().name())
                .var("actor", log.actorName())
                .var("detail", log.detail() != null ? log.detail() : "-")
                .var("time", LOG_TIME_FORMAT.format(Instant.ofEpochMilli(log.timestampMs())))
                .build()
        ));
    }
}
