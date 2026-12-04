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
import com.aether.minions.config.ParticlesConfig;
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
                var placeItem = job.placeItemOverride();
                EntryData.Builder b = EntryData.builder(session)
                    .skullOwner(viewer)
                    .attr(MenuSupport.SHOP_JOB, job)
                    .var("job_id", job.id())
                    .var("job_name", job.translatedName())
                    .var("price", runtime.config().formatMoney(job.shopPrice()))
                    .var("max_level", job.maxLevel())
                    .var("model_type", job.modelType().name());
                if (placeItem != null && runtime.itemFactory() != null) {
                    b.prototype(runtime.itemFactory().toBukkit(placeItem, viewer.getUniqueId(), viewer.getName()));
                } else {
                    b.iconOverride("PLAYER_HEAD");
                }
                return b.build();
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
                    .var("unlocked", unlocked)
                    .build();
            }
        ));

        registry.registerDataSource("minions:particles", MenuDataSource.<ParticleOption>ofSignal(
            (viewer, session) -> {
                MutableSignal<MinionSnapshot> sig = session.require(MenuSupport.MINION_SIGNAL);
                return sig.map(snap -> {
                    String active = snap.settings().selectedParticle();
                    var configured = runtime.config().particles().orderedEntries();
                    List<ParticleOption> options = new ArrayList<>(configured.size());
                    for (var e : configured) {
                        ParticlesConfig.ParticleEntry p = e.getValue();
                        boolean selected = active != null
                            && (active.equalsIgnoreCase(e.getKey()) || active.equalsIgnoreCase(p.particle()));
                        options.add(new ParticleOption(e.getKey(), p, selected));
                    }
                    return options;
                });
            },
            (viewer, session, opt) -> {
                ParticlesConfig.ParticleEntry p = opt.entry();
                boolean unlocked = p.permission().isEmpty() || runtime.limits().hasPermission(viewer, p.permission());
                String display = !p.displayName().isBlank() ? p.displayName() : p.particle();
                return EntryData.builder(session)
                    .iconOverride(p.icon())
                    .attr(MenuSupport.PARTICLE_NAME, p.particle())
                    .attr(MenuSupport.PARTICLE_ENTRY, p)
                    .attr(MenuSupport.PARTICLE_UNLOCKED, unlocked)
                    .var("particle", p.particle())
                    .parsedVar("particle_name", display)
                    .var("price", runtime.config().formatMoney(p.price()))
                    .var("unlocked", unlocked)
                    .var("selected", opt.selected())
                    .build();
            }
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
            (viewer, session, log) -> {
                var msgs = runtime.config().messages();
                String typeKey = "ui-labels.log-type." + log.logType().name().toLowerCase(java.util.Locale.ROOT).replace('_', '-');
                String typeLabel = msgs.raw(viewer.locale(), typeKey);
                if (typeLabel.isEmpty()) {
                    typeLabel = log.logType().name();
                }
                String datePattern = msgs.raw(viewer.locale(), "ui-labels.log-date-format");
                DateTimeFormatter formatter = LOG_TIME_FORMAT;
                if (!datePattern.isEmpty() && !"yyyy-MM-dd HH:mm:ss".equals(datePattern)) {
                    try {
                        formatter = DateTimeFormatter.ofPattern(datePattern).withZone(ZoneId.systemDefault());
                    } catch (IllegalArgumentException ignored) {
                    }
                }
                return EntryData.builder(session)
                    .skullOwner(log.actorId() != null ? Bukkit.getOfflinePlayer(log.actorId()) : null)
                    .var("type", typeLabel)
                    .var("actor", log.actorName())
                    .var("detail", log.detail() != null ? log.detail() : "-")
                    .var("time", formatter.format(Instant.ofEpochMilli(log.timestampMs())))
                    .build();
            }
        ));
    }

    private record ParticleOption(String key, ParticlesConfig.ParticleEntry entry, boolean selected) {
    }
}
