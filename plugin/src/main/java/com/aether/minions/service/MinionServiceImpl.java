package com.aether.minions.service;

import com.aether.minions.actor.MinionActor;
import com.aether.minions.api.appearance.ItemTemplateSpec;
import com.aether.minions.api.job.JobDefinition;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.api.port.MinionService;
import com.aether.minions.api.port.PriceValuationProvider;
import com.aether.protection.ProtectionProvider;
import com.aether.minions.config.JobSpec;
import com.aether.minions.config.MessageService;
import com.aether.minions.config.PluginConfig;
import com.aether.minions.runtime.MinionRuntime;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Public {@link MinionService} API implementation and Paper PDC payload serializer for
 * deployable minion placer items.
 */
public final class MinionServiceImpl implements MinionService {

    public static final NamespacedKey KEY_JOB_ID = new NamespacedKey("aetherminions", "job_id");
    public static final NamespacedKey KEY_LEVEL = new NamespacedKey("aetherminions", "level");
    public static final NamespacedKey KEY_HUNGER = new NamespacedKey("aetherminions", "hunger");
    public static final NamespacedKey KEY_STATS = new NamespacedKey("aetherminions", "stats");
    public static final NamespacedKey KEY_EXP = new NamespacedKey("aetherminions", "exp");
    public static final NamespacedKey KEY_CUSTOM_NAME = new NamespacedKey("aetherminions", "custom_name");
    public static final NamespacedKey KEY_SKIN_ID = new NamespacedKey("aetherminions", "skin_id");

    public record PlaceItemPayload(
        String jobId,
        int level,
        int hunger,
        long stats,
        int exp,
        @Nullable String customName,
        @Nullable String skinId
    ) {
    }

    private final MinionRuntime runtime;

    public MinionServiceImpl(MinionRuntime runtime) {
        this.runtime = runtime;
    }

    @Override
    public Optional<MinionSnapshot> getMinion(UUID minionId) {
        MinionActor actor = runtime.actor(minionId);
        return actor != null ? Optional.of(actor.snapshot()) : Optional.empty();
    }

    @Override
    public Optional<MinionSnapshot> getMinionAt(com.aether.minions.api.model.BlockPos position) {
        if (position == null) {
            return Optional.empty();
        }
        UUID id = runtime.actorIdAt(position);
        if (id == null) {
            return Optional.empty();
        }
        MinionActor actor = runtime.actor(id);
        return actor != null ? Optional.of(actor.snapshot()) : Optional.empty();
    }

    @Override
    public List<MinionSnapshot> getMinionsByOwner(UUID ownerId) {
        return runtime.snapshotsByOwner(ownerId);
    }

    @Override
    public Collection<MinionSnapshot> getAllMinions() {
        return runtime.allSnapshots();
    }

    @Override
    public Optional<JobDefinition> getJobDefinition(String jobId) {
        PluginConfig cfg = runtime.config();
        JobSpec spec = cfg.job(jobId);
        if (spec == null) {
            return Optional.empty();
        }
        return Optional.of(spec.toDefinition(cfg.main().defaultPlaceItem()));
    }

    @Override
    public Collection<JobDefinition> getJobDefinitions() {
        PluginConfig cfg = runtime.config();
        ItemTemplateSpec fallback = cfg.main().defaultPlaceItem();
        List<JobDefinition> out = new ArrayList<>(cfg.jobs().size());
        for (JobSpec spec : cfg.jobs().values()) {
            out.add(spec.toDefinition(fallback));
        }
        return List.copyOf(out);
    }

    @Override
    public ItemStack createMinionItem(String jobId, int level, int initialHunger) {
        return buildMinionItem(jobId, level, initialHunger, 0L, 0, null, null, null, null);
    }

    public ItemStack buildMinionItem(
        String jobId,
        int level,
        int hunger,
        long stats,
        int exp,
        @Nullable String customName,
        @Nullable String skinId,
        @Nullable UUID ownerId,
        @Nullable String ownerName
    ) {
        PluginConfig cfg = runtime.config();
        JobSpec spec = cfg.job(jobId);
        if (spec == null) {
            return ItemStack.empty();
        }
        int clampedLevel = Math.max(1, Math.min(spec.maxLevel(), level));
        JobSpec.JobLevelSpec lvSpec = spec.levelConfig(clampedLevel);
        int resolvedHunger = initialClampedHunger(hunger, lvSpec.maxHunger());
        ItemTemplateSpec template = spec.placeItemOverride() != null
            ? spec.placeItemOverride()
            : cfg.main().defaultPlaceItem();

        ItemStack stack = runtime.itemFactory().buildBukkit(
            template,
            ownerId,
            ownerName,
            MessageService.unparsed("job_id", spec.id()),
            MessageService.unparsed("job_name", spec.translatedName()),
            MessageService.unparsed("level", String.valueOf(clampedLevel)),
            MessageService.unparsed("hunger", String.valueOf(resolvedHunger)),
            MessageService.unparsed("max_hunger", String.valueOf(lvSpec.maxHunger())),
            MessageService.unparsed("stat", String.valueOf(stats))
        );
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            PersistentDataContainer pdc = meta.getPersistentDataContainer();
            pdc.set(KEY_JOB_ID, PersistentDataType.STRING, spec.id());
            pdc.set(KEY_LEVEL, PersistentDataType.INTEGER, clampedLevel);
            pdc.set(KEY_HUNGER, PersistentDataType.INTEGER, resolvedHunger);
            pdc.set(KEY_STATS, PersistentDataType.LONG, Math.max(0L, stats));
            pdc.set(KEY_EXP, PersistentDataType.INTEGER, Math.max(0, exp));
            if (customName != null && !customName.isBlank()) {
                pdc.set(KEY_CUSTOM_NAME, PersistentDataType.STRING, customName);
            }
            if (skinId != null && !skinId.isBlank()) {
                pdc.set(KEY_SKIN_ID, PersistentDataType.STRING, skinId);
            }
            stack.setItemMeta(meta);
        }
        return stack;
    }

    public static @Nullable PlaceItemPayload parseMinionItem(@Nullable ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return null;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return null;
        }
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        String jobId = pdc.get(KEY_JOB_ID, PersistentDataType.STRING);
        if (jobId == null || jobId.isBlank()) {
            return null;
        }
        int level = pdc.getOrDefault(KEY_LEVEL, PersistentDataType.INTEGER, 1);
        int hunger = pdc.getOrDefault(KEY_HUNGER, PersistentDataType.INTEGER, -1);
        long stats = pdc.getOrDefault(KEY_STATS, PersistentDataType.LONG, 0L);
        int exp = pdc.getOrDefault(KEY_EXP, PersistentDataType.INTEGER, 0);
        String name = pdc.get(KEY_CUSTOM_NAME, PersistentDataType.STRING);
        String skin = pdc.get(KEY_SKIN_ID, PersistentDataType.STRING);
        return new PlaceItemPayload(jobId, level, hunger, stats, exp, name, skin);
    }

    private static int initialClampedHunger(int requested, int maxHunger) {
        if (requested < 0) {
            return maxHunger;
        }
        return Math.min(maxHunger, Math.max(0, requested));
    }

    @Override
    public CompletableFuture<Boolean> setWorking(UUID minionId, boolean working) {
        MinionActor actor = runtime.actor(minionId);
        if (actor == null) {
            return CompletableFuture.completedFuture(false);
        }
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        actor.shard().execute(() -> {
            if (actor.snapshot().settings().working() != working) {
                actor.toggleWorking(minionId, "API");
            }
            future.complete(true);
        });
        return future;
    }

    @Override
    public CompletableFuture<Boolean> renameMinion(UUID minionId, String customName) {
        MinionActor actor = runtime.actor(minionId);
        if (actor == null) {
            return CompletableFuture.completedFuture(false);
        }
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        actor.shard().execute(() -> {
            actor.rename(minionId, "API", customName);
            future.complete(true);
        });
        return future;
    }

    @Override
    public CompletableFuture<Boolean> deleteMinion(UUID minionId) {
        return CompletableFuture.completedFuture(runtime.deleteMinion(minionId));
    }

    @Override
    public void registerPriceProvider(PriceValuationProvider provider) {
        runtime.worth().registerProvider(provider);
    }

    @Override
    public void registerProtectionProvider(ProtectionProvider provider) {
        runtime.protection().addProvider(provider);
    }
}
