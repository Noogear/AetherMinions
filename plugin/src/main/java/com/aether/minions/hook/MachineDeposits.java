package com.aether.minions.hook;

import com.aether.economy.AetherEconomySPI;
import com.aether.minions.job.JobServices;
import com.aether.runtime.spatial.BlockPos;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.DoubleFunction;

public final class MachineDeposits {
    public record Result(boolean success, String error, long treasury, long wallet, UUID islandId) {
        public Result(boolean success, String error, long treasury, long wallet) {
            this(success, error, treasury, wallet, null);
        }
    }
    public record Reservation(String error, DoubleFunction<CompletableFuture<Result>> commit, Runnable cancel, UUID islandId) {
        public Reservation(String error, DoubleFunction<CompletableFuture<Result>> commit, Runnable cancel) {
            this(error, commit, cancel, null);
        }
        public boolean accepted() { return commit != null; }
    }

    private MachineDeposits() {}

    public static CompletableFuture<Reservation> reserve(JobServices services, OfflinePlayer owner,
                                                         BlockPos position, double money) {
        long amount = scaled(money);
        if (amount <= 0) return CompletableFuture.completedFuture(new Reservation("invalid-amount", null, null));
        if (Bukkit.getPluginManager().getPlugin("AetherSky") == null) {
            var wallet = services.economy();
            if (!wallet.isAvailable()) return CompletableFuture.completedFuture(new Reservation("economy-unavailable", null, null));
            return CompletableFuture.completedFuture(new Reservation(null, actual -> wallet.depositAsync(services.plugin(), owner, actual)
                    .thenApply(ok -> new Result(ok, ok ? null : "wallet-deposit-failed", 0, ok ? scaled(actual) : 0)),
                    () -> {}));
        }
        var economy = Bukkit.getServicesManager().load(AetherEconomySPI.class);
        if (economy == null) return CompletableFuture.completedFuture(new Reservation("economy-unavailable", null, null));
        var context = new AetherEconomySPI.TxContext(UUID.randomUUID(), "AetherMinions",
                AetherEconomySPI.TxCategory.MACHINE_SALE, owner.getUniqueId(), null, null,
                new AetherEconomySPI.AnchorLocation(position.world(), position.x(), position.y(), position.z()),
                AetherEconomySPI.FundingPolicy.TREASURY_FIRST, false, false, "");
        return economy.reserveDeposit(context, amount, Duration.ofSeconds(10)).thenApply(result -> {
            if (!result.ok()) return new Reservation(result.errorCode(), null, null,
                    result.preview() != null ? result.preview().islandId() : null);
            return new Reservation(null, actual -> {
                long units = Math.min(amount, scaled(actual));
                if (units <= 0) return economy.cancelReservation(result.token(), "invalid-amount")
                        .thenApply(ignored -> new Result(false, "invalid-amount", 0, 0));
                return economy.commitDeposit(result.token(), units).thenApply(receipt -> {
                    var allocation = receipt.allocation();
                    return new Result(receipt.success(), receipt.errorCode(),
                            allocation == null ? 0 : allocation.treasuryDeltaScaled(),
                            allocation == null ? 0 : allocation.walletDeltaScaled());
                });
            }, () -> economy.cancelReservation(result.token(), "items-changed"));
        });
    }

    public static CompletableFuture<java.util.function.Supplier<CompletableFuture<Boolean>>> beginUpgrade(
            JobServices services, org.bukkit.entity.Player buyer, UUID owner, BlockPos position,
            double cost, java.util.concurrent.Executor global) {
        if (Bukkit.getServer() == null || Bukkit.getPluginManager().getPlugin("AetherSky") == null) {
            return CompletableFuture.supplyAsync(() -> {
                var refund = services.economy().withdrawRefundable(buyer, cost);
                return refund == null ? null : () -> CompletableFuture.supplyAsync(refund::getAsBoolean, global);
            }, global);
        }
        var economy = Bukkit.getServicesManager().load(AetherEconomySPI.class);
        if (economy == null) return CompletableFuture.completedFuture(null);
        var context = new AetherEconomySPI.TxContext(UUID.randomUUID(), "AetherMinions",
                AetherEconomySPI.TxCategory.MINION_UPGRADE, owner, buyer.getUniqueId(), null,
                new AetherEconomySPI.AnchorLocation(position.world(), position.x(), position.y(), position.z()),
                AetherEconomySPI.FundingPolicy.TREASURY_FIRST, true, false, "upgrade");
        return economy.beginDebit(context, scaled(cost)).thenApply(handle ->
                handle.receipt().success() ? () -> handle.refund("upgrade-changed")
                        .thenApply(AetherEconomySPI.TxReceipt::success) : null);
    }

    private static long scaled(double amount) {
        if (!Double.isFinite(amount) || amount <= 0) return 0;
        try {
            return BigDecimal.valueOf(amount).movePointRight(2).setScale(0, RoundingMode.HALF_UP).longValueExact();
        } catch (ArithmeticException overflow) {
            return 0;
        }
    }
}
