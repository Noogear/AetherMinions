package com.aether.minions.actor;

import com.aether.minions.api.model.MinionStorageEntry;
import com.aether.minions.storage.MinionStorage;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.UUID;

/**
 * Sale retry backoff, escrow recovery/review state, and linked-chest unsellable revision tracker
 * owned by a single {@link MinionActor}.
 */
final class MinionSaleCoordinator {

    private final MinionActor actor;

    private volatile boolean salePaused;
    private long nextSaleAttemptMs;
    private long saleRetryGeneration;
    private long lastSaleNoticeMs;
    private int saleFailures;
    private @Nullable String saleStatusKey;
    private volatile long linkedChestUnsellableRev = -1L;
    private volatile long linkedChestUnsellableConfigRev = -1L;

    MinionSaleCoordinator(MinionActor actor) {
        this.actor = actor;
    }

    boolean isSalePaused() {
        return salePaused || System.currentTimeMillis() < nextSaleAttemptMs;
    }

    boolean isPausedForStats() {
        return !actor.settings.working() || recoveryRequired() || isSalePaused();
    }

    @Nullable String saleStatusKey() {
        return saleStatusKey;
    }

    int recoveryEscrowCount() {
        int sum = 0;
        for (MinionStorageEntry e : actor.recoveryEscrow) {
            sum += e.amount();
        }
        return sum;
    }

    int reviewEscrowCount() {
        int sum = 0;
        for (MinionStorageEntry e : actor.reviewEscrow) {
            sum += e.amount();
        }
        return sum;
    }

    boolean recoveryRequired() {
        return !actor.recoveryEscrow.isEmpty() || !actor.reviewEscrow.isEmpty();
    }

    int resolveSaleReview(boolean release) {
        int entries = actor.reviewEscrow.size();
        if (entries == 0) return 0;
        if (release) actor.recoveryEscrow.addAll(actor.reviewEscrow);
        actor.reviewEscrow.clear();
        saleStatusKey = null;
        nextSaleAttemptMs = 0L;
        actor.publishChange(true, MinionStorage.DIRTY_CORE | MinionStorage.DIRTY_STORAGE);
        actor.wakeFromDormancy();
        return entries;
    }

    boolean isLinkedChestUnchangedUnsellable(long chestRevision, long configRevision) {
        return chestRevision >= 0L
            && linkedChestUnsellableRev == chestRevision
            && linkedChestUnsellableConfigRev == configRevision;
    }

    void markLinkedChestUnsellable(long chestRevision, long configRevision) {
        if (chestRevision >= 0L) {
            this.linkedChestUnsellableRev = chestRevision;
            this.linkedChestUnsellableConfigRev = configRevision;
        }
    }

    void clearLinkedChestUnsellable() {
        this.linkedChestUnsellableRev = -1L;
        this.linkedChestUnsellableConfigRev = -1L;
    }

    void retrySale(long generation, boolean bankSpaceFreed) {
        if (generation != saleRetryGeneration) return;
        salePaused = false;
        nextSaleAttemptMs = 0L;
        actor.tickEngine.resetActionTicksToReady();
        if (bankSpaceFreed) {
            saleFailures = 0;
            clearLinkedChestUnsellable();
            actor.wakeFromDormancy();
        }
    }

    void recordSaleRoute(@Nullable String error, @Nullable UUID islandId) {
        UUID fullBankIsland = "bank-cap-reached".equals(error) ? islandId : null;
        String state = switch (error == null ? "" : error) {
            case "bank-cap-reached" -> "ui-labels.status-bank-full";
            case "machine-no-access" -> "ui-labels.status-no-machine-access";
            case "settlement-unknown" -> "ui-labels.status-review-locked";
            default -> null;
        };
        long generation = ++saleRetryGeneration;
        if (state != null) {
            long now = System.currentTimeMillis();
            long seconds = switch (Math.min(2, saleFailures++)) {
                case 0 -> 2;
                case 1 -> 10;
                default -> 60;
            };
            nextSaleAttemptMs = now + seconds * 1_000L;
            salePaused = true;
            actor.services.scheduleSaleRetry(actor, fullBankIsland, seconds, generation);
            if (!state.equals(saleStatusKey) && (lastSaleNoticeMs == 0L || now - lastSaleNoticeMs >= 300_000L)
                && actor.services.plugin() != null && Bukkit.getServer() != null) {
                Player owner = Bukkit.getPlayer(actor.ownerId);
                if (owner != null) {
                    lastSaleNoticeMs = now;
                    owner.getScheduler().run(actor.services.plugin(), _ -> actor.services.config().messages().send(owner, state), null);
                }
            }
        } else {
            actor.services.cancelSaleRetry(actor.id());
            saleFailures = 0;
            salePaused = false;
            nextSaleAttemptMs = 0L;
        }
        boolean statusChanged = !Objects.equals(saleStatusKey, state);
        saleStatusKey = state;
        if (statusChanged) {
            actor.services.invalidatePlayerPapiCaches(actor.ownerId);
        }
    }

    boolean saleBlocksPickup(boolean storageSalePending, boolean payoutPending, boolean regionJobInFlight) {
        return !actor.reviewEscrow.isEmpty()
            || storageSalePending
            || payoutPending
            || ("seller".equals(actor.jobId) && regionJobInFlight);
    }
}
