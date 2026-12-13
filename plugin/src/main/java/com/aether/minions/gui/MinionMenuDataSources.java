package com.aether.minions.gui;

import com.aether.gui.menu.AetherSignal;
import com.aether.gui.menu.EntryData;
import com.aether.gui.menu.MenuDataSource;
import com.aether.gui.menu.MenuModule;
import com.aether.gui.menu.MenuRegistry;
import com.aether.gui.menu.MutableAetherSignal;
import com.aether.item.GuiItems;
import com.aether.minions.api.model.MinionLogEntry;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.api.model.MinionStorageEntry;
import com.aether.minions.config.CosmeticsConfig;
import com.aether.minions.config.JobSpec;
import com.aether.minions.runtime.MinionRuntime;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Declarative {@link MenuModule} registering all AetherMinions v2 {@link MenuDataSource} providers.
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
        registry.registerDataSource("minions:mine", MenuDataSource.<MinionSnapshot>ofSignal(
            (viewer, session) -> {
                MutableAetherSignal<Integer> refreshSig = session.get(MenuSupport.HUB_REFRESH_SIGNAL);
                AetherSignal<Integer> trigger = refreshSig != null ? refreshSig : AetherSignal.of(0);
                return trigger.map(tick -> {
                    MutableAetherSignal<MenuSupport.HubFilter> filterSig = session.get(MenuSupport.HUB_FILTER_SIGNAL);
                    MenuSupport.HubFilter filter = filterSig != null ? filterSig.get() : MenuSupport.HubFilter.ALL;
                    boolean disableHunger = runtime.config().main().gameplay().disableHunger();
                    List<MinionSnapshot> mine = new ArrayList<>();
                    for (MinionSnapshot snap : runtime.snapshotsByOwner(viewer.getUniqueId())) {
                        if (filter.matches(snap, disableHunger)) {
                            mine.add(snap);
                        }
                    }
                    mine.sort(Comparator.comparing(MinionSnapshot::jobId).thenComparing(MinionSnapshot::displayName));
                    return mine;
                });
            },
            (viewer, session, snap) -> {
                EntryData.Builder b = EntryData.builder(session)
                    .skullOwner(resolveSkullOwner(snap.ownerId(), snap.ownerName()))
                    .attr(MenuSupport.MINION_ID, snap.id())
                    .remember(snap);
                MenuSupport.populateSnapshotEntry(runtime, viewer.locale(), snap, b);
                return b.build();
            }
        ));

        registry.registerDataSource("minions:admin", MenuDataSource.<MinionSnapshot>ofSignal(
            (viewer, session) -> {
                MutableAetherSignal<Integer> refreshSig = session.get(MenuSupport.HUB_REFRESH_SIGNAL);
                AetherSignal<Integer> trigger = refreshSig != null ? refreshSig : AetherSignal.of(0);
                return trigger.map(tick -> {
                    if (!viewer.hasPermission("aetherminions.admin") && !viewer.hasPermission("aetherminions.admin.list")) {
                        return List.<MinionSnapshot>of();
                    }
                    UUID targetOwner = session.get(MenuSupport.ADMIN_TARGET_ID);
                    List<MinionSnapshot> all = new ArrayList<>(
                        targetOwner != null ? runtime.snapshotsByOwner(targetOwner) : runtime.allSnapshots()
                    );
                    all.sort(Comparator.comparing(MinionSnapshot::ownerName).thenComparing(MinionSnapshot::jobId));
                    return all;
                });
            },
            (viewer, session, snap) -> {
                EntryData.Builder b = EntryData.builder(session)
                    .skullOwner(resolveSkullOwner(snap.ownerId(), snap.ownerName()))
                    .attr(MenuSupport.MINION_ID, snap.id())
                    .remember(snap);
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
                    .var("is_high_cost", MenuSupport.isHighCost(runtime, job.shopPrice()))
                    .var("max_level", job.maxLevel())
                    .var("model_type", job.modelType().name())
                    .loreVar("job_description", job.description());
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
                MutableAetherSignal<MinionSnapshot> sig = session.require(MenuSupport.MINION_SIGNAL);
                return sig.map(MinionSnapshot::storage);
            },
            (viewer, session, entry) -> {
                ItemStack proto = entry.prototype().clone();
                proto.setAmount(Math.min(64, Math.max(1, entry.amount())));
                double unitPrice = runtime.worth().unitPrice(entry.prototype(), viewer);
                double totalPrice = unitPrice > 0.0 ? unitPrice * entry.amount() : 0.0;
                return EntryData.builder(session)
                    .prototype(proto)
                    .attr(MenuSupport.STORAGE_ENTRY, entry)
                    .remember(entry)
                    .var("amount", entry.amount())
                    .var("unit_price", runtime.config().formatMoney(unitPrice))
                    .var("total_price", runtime.config().formatMoney(totalPrice))
                    .build();
            }
        ));

        registry.registerDataSource("minions:trusted", MenuDataSource.<UUID>ofSignal(
            (viewer, session) -> {
                MutableAetherSignal<MinionSnapshot> sig = session.require(MenuSupport.MINION_SIGNAL);
                return sig.map(s -> List.copyOf(s.trustedPlayers()));
            },
            (viewer, session, uuid) -> {
                String cachedName = resolvePlayerName(uuid);
                String name = cachedName != null
                    ? cachedName
                    : runtime.config().messages().raw(viewer.locale(), "ui-labels.unknown-player");
                return EntryData.builder(session)
                    .skullOwner(resolveSkullOwner(uuid, cachedName))
                    .attr(MenuSupport.TRUSTED_ID, uuid)
                    .attr(MenuSupport.TRUSTED_NAME, name)
                    .var("target", name)
                    .var("uuid", uuid.toString())
                    .build();
            }
        ));

        registry.registerDataSource("minions:skins", MenuDataSource.<SkinOption>ofSignal(
            (viewer, session) -> {
                MutableAetherSignal<MinionSnapshot> sig = session.require(MenuSupport.MINION_SIGNAL);
                return sig.map(snap -> {
                    String active = snap.skinId();
                    List<SkinOption> options = new ArrayList<>();
                    for (Map.Entry<String, CosmeticsConfig.SkinEntry> e : runtime.config().skinEntries().entrySet()) {
                        boolean selected = active != null && active.equalsIgnoreCase(e.getKey());
                        options.add(new SkinOption(e.getKey(), e.getValue(), selected));
                    }
                    return options;
                });
            },
            (viewer, session, opt) -> {
                String skinId = opt.id();
                CosmeticsConfig.SkinEntry skin = opt.entry();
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
                    .var("model", skin.resolvedModelType().name())
                    .var("status", statusLbl)
                    .var("unlocked", unlocked)
                    .var("selected", opt.selected())
                    .loreVar("skin_description", skin.description())
                    .build();
            }
        ));

        registry.registerDataSource("minions:particles", MenuDataSource.<ParticleOption>ofSignal(
            (viewer, session) -> {
                MutableAetherSignal<MinionSnapshot> sig = session.require(MenuSupport.MINION_SIGNAL);
                return sig.map(snap -> {
                    String active = snap.settings().selectedParticle();
                    var configured = runtime.config().cosmetics().orderedParticles();
                    List<ParticleOption> options = new ArrayList<>(configured.size());
                    for (var e : configured) {
                        CosmeticsConfig.ParticleEntry p = e.getValue();
                        boolean selected = active != null
                            && (active.equalsIgnoreCase(e.getKey()) || active.equalsIgnoreCase(p.particle()));
                        options.add(new ParticleOption(e.getKey(), p, selected));
                    }
                    return options;
                });
            },
            (viewer, session, opt) -> {
                CosmeticsConfig.ParticleEntry p = opt.entry();
                boolean unlocked = p.permission().isEmpty() || runtime.limits().hasPermission(viewer, p.permission());
                String display = p.effectiveDisplayName();
                String statusLbl = runtime.config().messages().raw(
                    viewer.locale(), unlocked ? "ui-labels.skin-unlocked" : "ui-labels.skin-locked"
                );
                String priceLbl = p.price() <= 0.0
                    ? runtime.config().messages().raw(viewer.locale(), "ui-labels.price-free")
                    : runtime.config().formatMoney(p.price());
                return EntryData.builder(session)
                    .iconOverride(p.icon())
                    .attr(MenuSupport.PARTICLE_NAME, p.particle())
                    .attr(MenuSupport.PARTICLE_ENTRY, p)
                    .attr(MenuSupport.PARTICLE_UNLOCKED, unlocked)
                    .var("particle", p.particle())
                    .parsedVar("particle_name", display)
                    .var("price", priceLbl)
                    .var("is_free", p.price() <= 0.0)
                    .var("status", statusLbl)
                    .var("unlocked", unlocked)
                    .var("selected", opt.selected())
                    .loreVar("particle_description", p.description())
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
                String typeKey = "ui-labels.log-type." + log.logType().name().toLowerCase(Locale.ROOT).replace('_', '-');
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
                    .skullOwner(log.actorId() != null ? resolveSkullOwner(log.actorId(), log.actorName()) : null)
                    .var("type", typeLabel)
                    .var("actor", log.actorName())
                    .var("detail", log.detail() != null ? log.detail() : "-")
                    .var("time", formatter.format(Instant.ofEpochMilli(log.timestampMs())))
                    .build();
            }
        ));
    }

    private @Nullable String resolvePlayerName(UUID uuid) {
        if (Bukkit.getServer() == null) return null;
        var online = Bukkit.getPlayer(uuid);
        if (online != null) return online.getName();
        var cache = runtime.playerIdentityCache();
        return cache != null ? cache.findName(uuid).orElse(null) : null;
    }

    private @Nullable OfflinePlayer resolveSkullOwner(UUID uuid, @Nullable String knownName) {
        if (Bukkit.getServer() == null) return null;
        var online = Bukkit.getPlayer(uuid);
        if (online != null) return online;
        String name = (knownName != null && !knownName.isBlank()) ? knownName : resolvePlayerName(uuid);
        if (name != null && !name.isBlank()) {
            OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(name);
            if (cached != null && uuid.equals(cached.getUniqueId())) {
                return cached;
            }
        }
        return null;
    }

    private record SkinOption(String id, CosmeticsConfig.SkinEntry entry, boolean selected) {
    }

    private record ParticleOption(String key, CosmeticsConfig.ParticleEntry entry, boolean selected) {
    }
}
