package com.aether.minions.api.port;

import com.aether.protection.ProtectionProvider;
import com.aether.minions.api.job.JobDefinition;
import com.aether.minions.api.model.BlockPos;
import com.aether.minions.api.model.MinionSnapshot;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Primary async-first management API exposed via {@link com.aether.minions.api.AetherMinionsAPI}.
 */
public interface MinionService {

    Optional<MinionSnapshot> getMinion(UUID minionId);

    default Optional<MinionSnapshot> getMinionAt(BlockPos position) {
        if (position == null) {
            return Optional.empty();
        }
        return getAllMinions().stream()
            .filter(snapshot -> snapshot.position().equals(position))
            .findFirst();
    }

    List<MinionSnapshot> getMinionsByOwner(UUID ownerId);

    Collection<MinionSnapshot> getAllMinions();

    Optional<JobDefinition> getJobDefinition(String jobId);

    Collection<JobDefinition> getJobDefinitions();

    /**
     * Builds a single deployable minion placer item.
     *
     * @param jobId         configured job identifier
     * @param level         starting level (clamped to job limits)
     * @param initialHunger starting hunger ({@code < 0} for full hunger)
     */
    @Nullable ItemStack createMinionItem(String jobId, int level, int initialHunger);

    /**
     * Builds a deployable minion placer item stack with an explicit item count.
     */
    default @Nullable ItemStack createMinionItemStack(String jobId, int level, int initialHunger, int stackAmount) {
        ItemStack stack = createMinionItem(jobId, level, initialHunger);
        if (stack != null && !stack.getType().isAir()) {
            stack.setAmount(Math.max(1, Math.min(stack.getMaxStackSize(), stackAmount)));
        }
        return stack;
    }

    CompletableFuture<Boolean> setWorking(UUID minionId, boolean working);

    CompletableFuture<Boolean> renameMinion(UUID minionId, String newName);

    CompletableFuture<Boolean> deleteMinion(UUID minionId);

    void registerPriceProvider(PriceValuationProvider provider);

    void registerProtectionProvider(ProtectionProvider provider);
}
