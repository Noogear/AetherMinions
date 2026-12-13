package com.aether.minions.hook;

import com.aether.economy.MoneyMath128;
import com.aether.economy.MoneyMath128.Rounding;
import com.aether.economy.ledger.AccountId;
import com.aether.economy.ledger.AnchorLocation;
import com.aether.economy.ledger.CurrencyId;
import com.aether.economy.ledger.CurrencySpec;
import com.aether.economy.ledger.EconomyError;
import com.aether.economy.ledger.EconomyLedgerService;
import com.aether.economy.ledger.ExpenseRequest;
import com.aether.economy.ledger.FundingPolicy;
import com.aether.economy.ledger.IncomeRequest;
import com.aether.economy.ledger.IncomeRoutingPolicyProvider;
import com.aether.economy.ledger.LedgerLeg;
import com.aether.economy.ledger.MultiLegTransfer;
import com.aether.economy.ledger.RoutedTransferReceipt;
import com.aether.economy.ledger.RoutingPlan;
import com.aether.economy.ledger.TxChannel;
import com.aether.economy.pricing.PricingEngineSPI;
import com.aether.economy.pricing.PricingEngineSPI.CommittedLine;
import com.aether.economy.pricing.PricingEngineSPI.MarginalBatchQuote;
import com.aether.economy.pricing.PricingEngineSPI.MarginalItem;
import com.aether.economy.pricing.PricingEngineSPI.MarginalLineQuote;
import com.aether.economy.pricing.PricingEngineSPI.TradeCommit;
import com.aether.economy.pricing.PricingEngineSPI.TradeSide;
import com.aether.minions.job.JobServices;
import com.aether.runtime.spatial.BlockPos;
import com.aether.runtime.hub.AetherServices;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

/**
 * ABI-v3 economy gateway for AetherMinions: batch marginal quoting via {@link PricingEngineSPI},
 * island-aware income/expense routing via {@link EconomyLedgerService}, and zero {@code BigDecimal} hot paths.
 */
public final class MachineDeposits {
    public record Result(boolean success, @Nullable String error, long treasury, long wallet, @Nullable UUID islandId) {
        public Result(boolean success, @Nullable String error, long treasury, long wallet) {
            this(success, error, treasury, wallet, null);
        }
    }

    private MachineDeposits() {}

    /**
     * Quotes, taxes, routes income through {@link EconomyLedgerService#routeIncomeBatch(List)},
     * then reports the committed volume to {@link PricingEngineSPI}.
     */
    public static CompletableFuture<Result> sell(
            UUID ownerId,
            @Nullable BlockPos position,
            List<MarginalItem> items,
            double taxPercent,
            @Nullable WorthService fallbackWorth
    ) {
        EconomyLedgerService ledger = ledger();
        if (ledger == null || items == null || items.isEmpty()) {
            return CompletableFuture.completedFuture(new Result(false, "economy-unavailable", 0L, 0L));
        }
        PricingEngineSPI prices = prices();
        CurrencySpec primary = ledger.currencies().primary();
        double netFactor = Math.clamp(1.0 - (Math.max(0.0, taxPercent) / 100.0), 0.0, 1.0);

        Map<CurrencyId, Long> payouts = new LinkedHashMap<>();
        MarginalBatchQuote batch = null;
        List<CommittedLine> committedLines = new ArrayList<>();

        if (prices != null) {
            batch = prices.quoteBatch(TradeSide.SELL, TxChannel.MINION_AUTO, ownerId, items);
            if (batch.isEmpty()) {
                return CompletableFuture.completedFuture(new Result(false, "unsellable", 0L, 0L));
            }
            for (MarginalLineQuote line : batch.lines()) {
                if (line.acceptedQty() <= 0) continue;
                long netMinor = applyFactor(line.netMinor(), netFactor);
                long overflowMinor = line.overflowCurrency() != null ? applyFactor(line.overflowMinor(), netFactor) : 0L;
                try {
                    if (netMinor > 0L) payouts.merge(line.currency(), netMinor, Math::addExact);
                    if (overflowMinor > 0L && line.overflowCurrency() != null) {
                        payouts.merge(line.overflowCurrency(), overflowMinor, Math::addExact);
                    }
                } catch (ArithmeticException overflow) {
                    return CompletableFuture.completedFuture(new Result(false, mapError(EconomyError.OVERFLOW), 0L, 0L));
                }
                if (netMinor > 0L || overflowMinor > 0L) {
                    committedLines.add(new CommittedLine(
                            line.productOrPoolKey(), line.acceptedQty(),
                            Math.max(line.grossMinor(), netMinor), netMinor,
                            line.overflowCurrency(), overflowMinor
                    ));
                }
            }
        } else if (fallbackWorth != null) {
            double total = 0.0;
            for (MarginalItem item : items) {
                double unit = fallbackWorth.unitPrice(item.prototype(), (UUID) null);
                if (unit > 0.0 && Double.isFinite(unit)) {
                    total += unit * item.quantity();
                }
            }
            long netMinor = MoneyMath128.fromDouble(total * netFactor, primary.scale(), Rounding.FLOOR);
            if (netMinor > 0L) {
                payouts.put(primary.id(), netMinor);
            }
        } else {
            return CompletableFuture.completedFuture(new Result(false, "economy-unavailable", 0L, 0L));
        }

        if (payouts.isEmpty()) {
            return CompletableFuture.completedFuture(new Result(false, "unsellable", 0L, 0L));
        }

        AnchorLocation anchor = position != null
                ? new AnchorLocation(position.world(), position.x(), position.y(), position.z())
                : null;

        long primaryTreasuryMinor = 0L;
        long primaryWalletMinor = 0L;
        UUID routedIslandId = null;
        UUID saleId = UUID.randomUUID();
        List<IncomeRequest> requests = new ArrayList<>(payouts.size());
        payouts.forEach((currency, amount) -> requests.add(new IncomeRequest(
                saleId, TxChannel.MINION_AUTO, "AetherMinions", currency, ownerId, ownerId, null,
                anchor, amount, AccountId.systemMint("minion_auto"), true, "minion_sell")));
        var settlement = ledger.routeIncomeBatch(requests);
        if (!settlement.receipt().success()) {
            return CompletableFuture.completedFuture(new Result(false, mapError(settlement.receipt().error()),
                    0L, 0L, settlement.rejectedIslandId()));
        }
        var receipt = settlement.payouts().get(primary.id());
        if (receipt != null) {
            primaryTreasuryMinor = receipt.treasuryDeltaMinor() + receipt.rentDeltaMinor();
            primaryWalletMinor = receipt.walletDeltaMinor();
            routedIslandId = receipt.islandId();
        }

        if (prices != null && batch != null && !committedLines.isEmpty()) {
            try {
                prices.commitTrade(new TradeCommit(batch.quoteId(), TradeSide.SELL, TxChannel.MINION_AUTO, ownerId, committedLines));
            } catch (RuntimeException failure) {
                System.getLogger(MachineDeposits.class.getName()).log(System.Logger.Level.ERROR,
                        "Market update failed after payment " + saleId, failure);
            }
        }

        long treasuryScaled = MoneyMath128.scaleShift(primaryTreasuryMinor, primary.scale(), 2, Rounding.FLOOR);
        long walletScaled = MoneyMath128.scaleShift(primaryWalletMinor, primary.scale(), 2, Rounding.FLOOR);
        return CompletableFuture.completedFuture(new Result(true, null, treasuryScaled, walletScaled, routedIslandId));
    }

    /** Routes a minion upgrade charge through {@link TxChannel#MINION_UPGRADE} with atomic multi-leg rollback. */
    public static CompletableFuture<Supplier<CompletableFuture<Boolean>>> beginUpgrade(
            JobServices services, Player buyer, UUID owner, @Nullable BlockPos position, double cost, Executor global) {
        EconomyLedgerService ledger = services.ledger();
        if (ledger == null || !Double.isFinite(cost) || cost <= 0.0) {
            return CompletableFuture.completedFuture(null);
        }
        CurrencySpec currency = ledger.currencies().primary();
        long amount;
        try {
            amount = MoneyMath128.fromDouble(cost, currency.scale(), Rounding.CEIL);
        } catch (ArithmeticException e) {
            return CompletableFuture.completedFuture(null);
        }
        if (amount <= 0L) {
            return CompletableFuture.completedFuture(null);
        }

        UUID payer = buyer.getUniqueId();
        AnchorLocation anchor = position != null
                ? new AnchorLocation(position.world(), position.x(), position.y(), position.z())
                : null;
        AccountId sink = AccountId.taxSink("minion_upgrade");
        ExpenseRequest req = new ExpenseRequest(
                UUID.randomUUID(), TxChannel.MINION_UPGRADE, "AetherMinions", currency.id(),
                payer, payer, null, anchor, amount, FundingPolicy.TREASURY_FIRST,
                true, sink, false, "minion_upgrade"
        );

        IncomeRoutingPolicyProvider policy = ledger.routingPolicy();
        List<LedgerLeg> chargeLegs;
        List<LedgerLeg> refundLegs;
        Runnable onCommitted;

        if (policy != null) {
            RoutingPlan plan = policy.planExpense(req, ledger);
            if (!plan.allowed()) {
                return CompletableFuture.completedFuture(null);
            }
            chargeLegs = plan.legs();
            onCommitted = plan.onCommitted();
            refundLegs = new ArrayList<>(3);
            refundLegs.add(new LedgerLeg(AccountId.systemMint("minion_upgrade_refund"), currency.id(), -amount, false, Long.MAX_VALUE));
            if (plan.treasuryDeltaMinor() < 0L && plan.islandId() != null) {
                refundLegs.add(new LedgerLeg(AccountId.island(plan.islandId()), currency.id(), -plan.treasuryDeltaMinor(), false, Long.MAX_VALUE));
            }
            if (plan.walletDeltaMinor() < 0L) {
                refundLegs.add(new LedgerLeg(AccountId.player(payer), currency.id(), -plan.walletDeltaMinor(), false, Long.MAX_VALUE));
            }
        } else {
            chargeLegs = List.of(
                    new LedgerLeg(AccountId.player(payer), currency.id(), -amount, true, currency.maxBalanceMinor()),
                    new LedgerLeg(sink, currency.id(), amount, false, Long.MAX_VALUE)
            );
            refundLegs = List.of(
                    new LedgerLeg(AccountId.systemMint("minion_upgrade_refund"), currency.id(), -amount, false, Long.MAX_VALUE),
                    new LedgerLeg(AccountId.player(payer), currency.id(), amount, false, currency.maxBalanceMinor())
            );
            onCommitted = null;
        }

        MultiLegTransfer charge = new MultiLegTransfer(
                req.txId(), TxChannel.MINION_UPGRADE, "AetherMinions", payer, chargeLegs, false, "minion_upgrade"
        );
        MultiLegTransfer refund = new MultiLegTransfer(
                UUID.randomUUID(), TxChannel.REFUND, "AetherMinions", payer, refundLegs, false, "minion_upgrade_rollback"
        );
        return ledger.submit(charge).<Supplier<CompletableFuture<Boolean>>>thenApply(receipt -> {
            if (!receipt.success()) {
                return null;
            }
            if (onCommitted != null) {
                onCommitted.run();
            }
            return () -> ledger.submit(refund).thenApply(r -> r.success()).toCompletableFuture();
        }).toCompletableFuture();
    }

    /** Routes UI / teleport / feed / cosmetic purchases natively via {@link EconomyLedgerService}. */
    public static boolean chargePlayer(
            @Nullable EconomyLedgerService ledger,
            Player buyer,
            @Nullable BlockPos position,
            double cost,
            TxChannel channel,
            String note
    ) {
        if (!Double.isFinite(cost) || cost <= 0.0) {
            return true;
        }
        if (ledger == null) {
            return false;
        }
        CurrencySpec currency = ledger.currencies().primary();
        long amount;
        try {
            amount = MoneyMath128.fromDouble(cost, currency.scale(), Rounding.CEIL);
        } catch (ArithmeticException e) {
            return false;
        }
        if (amount <= 0L) {
            return true;
        }
        AnchorLocation anchor = position != null
                ? new AnchorLocation(position.world(), position.x(), position.y(), position.z())
                : null;
        RoutedTransferReceipt receipt = ledger.routeExpense(new ExpenseRequest(
                UUID.randomUUID(),
                channel,
                "AetherMinions",
                currency.id(),
                buyer.getUniqueId(),
                buyer.getUniqueId(),
                null,
                anchor,
                amount,
                FundingPolicy.WALLET_FIRST,
                true,
                AccountId.taxSink(note),
                false,
                note
        ));
        return receipt.success();
    }

    public static List<MarginalItem> toMarginalItems(List<ItemStack> stacks) {
        List<MarginalItem> out = new ArrayList<>(stacks.size());
        for (int i = 0; i < stacks.size(); i++) {
            ItemStack s = stacks.get(i);
            if (s != null && !s.getType().isAir() && s.getAmount() > 0) {
                out.add(new MarginalItem(i, s.asOne(), s.getAmount()));
            }
        }
        return out;
    }

    static @Nullable PricingEngineSPI prices() {
        return AetherServices.find(PricingEngineSPI.class);
    }

    static @Nullable EconomyLedgerService ledger() {
        return AetherServices.find(EconomyLedgerService.class);
    }

    private static long applyFactor(long minor, double factor) {
        if (minor <= 0L || factor <= 0.0) return 0L;
        if (factor >= 1.0) return minor;
        return Math.max(0L, (long) Math.floor(minor * factor));
    }

    private static @Nullable String mapError(@Nullable EconomyError error) {
        if (error == null) return "economy-unavailable";
        return switch (error) {
            case CAPACITY -> "bank-cap-reached";
            case NO_PERMISSION -> "machine-no-access";
            default -> error.name().toLowerCase(java.util.Locale.ROOT);
        };
    }
}
