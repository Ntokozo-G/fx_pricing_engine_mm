package com.fixprice.engine;

import com.fixprice.common.Instrument;
import com.fixprice.fix.Log;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Centralized pre-trade risk checks and circuit breaker. Engine-loop only.
 */
public final class RiskManager {
    private static final long ONE_MINUTE_NANOS = 60_000_000_000L;

    private final RiskLimits limits;
    private final Positions positions;
    private final AggregatedBook book;
    private final Map<String, Instrument> instruments;
    private final Map<String, Deque<Long>> orderTimestamps = new HashMap<>();
    private volatile boolean circuitBreakerTripped;
    private double lastPnl;

    public RiskManager(RiskLimits limits, Positions positions, AggregatedBook book,
                       Map<String, Instrument> instruments) {
        this.limits = limits;
        this.positions = positions;
        this.book = book;
        this.instruments = instruments;
    }

    /**
     * Pre-trade risk check. Returns null if the order passes, or a rejection reason string.
     */
    public String checkOrder(String client, String symbol, boolean clientBuys, double qty,
                             double price, Instrument inst) {
        if (circuitBreakerTripped) return "circuit breaker";
        if (qty > limits.maxClientOrder()) return "size outside limits";

        double notional = qty * price;
        if (notional > limits.maxClientNotional()) return "notional limit";

        double weSigned = clientBuys ? -qty : qty;
        double before = positions.qty(symbol);
        double after = before + weSigned;
        if (Math.abs(after) > limits.maxPosition() && Math.abs(after) > Math.abs(before))
            return "position limit";

        double gross = grossNotional();
        if (gross + notional > limits.maxGrossNotional()) return "gross notional limit";

        long now = System.nanoTime();
        Deque<Long> stamps = orderTimestamps.computeIfAbsent(client, k -> new ArrayDeque<>());
        pruneOld(stamps, now);
        if (stamps.size() >= limits.maxOrdersPerMinute()) return "rate limit";
        stamps.addLast(now);

        return null;
    }

    public void checkCircuitBreaker(double totalPnlUsd) {
        lastPnl = totalPnlUsd;
        if (!circuitBreakerTripped && totalPnlUsd < limits.dailyLossLimitUsd()) {
            circuitBreakerTripped = true;
            Log.warn("risk", "CIRCUIT BREAKER TRIPPED — P&L " +
                    String.format(java.util.Locale.US, "%.2f", totalPnlUsd) +
                    " breached limit " +
                    String.format(java.util.Locale.US, "%.2f", limits.dailyLossLimitUsd()));
        }
    }

    public boolean isCircuitBreakerTripped() { return circuitBreakerTripped; }

    public void resetCircuitBreaker() {
        circuitBreakerTripped = false;
        Log.info("risk", "circuit breaker reset");
    }

    public RiskSnapshot snapshot() {
        Map<String, Double> utilisation = new LinkedHashMap<>();
        for (var e : positions.all().entrySet()) {
            double pct = limits.maxPosition() > 0
                    ? (Math.abs(e.getValue().qty()) / limits.maxPosition()) * 100.0 : 0;
            utilisation.put(e.getKey(), pct);
        }

        long now = System.nanoTime();
        Map<String, Integer> rates = new LinkedHashMap<>();
        for (var e : orderTimestamps.entrySet()) {
            pruneOld(e.getValue(), now);
            rates.put(e.getKey(), e.getValue().size());
        }

        return new RiskSnapshot(circuitBreakerTripped, grossNotional(), limits.maxGrossNotional(),
                lastPnl, limits.dailyLossLimitUsd(), utilisation, rates);
    }

    private double grossNotional() {
        double total = 0;
        long now = System.nanoTime();
        for (var e : positions.all().entrySet()) {
            double qty = Math.abs(e.getValue().qty());
            if (qty < 1) continue;
            AggregatedBook.Best best = book.best(e.getKey(), now);
            double mid = best != null ? best.mid() : instruments.get(e.getKey()).startMid();
            total += qty * mid;
        }
        return total;
    }

    private static void pruneOld(Deque<Long> stamps, long now) {
        while (!stamps.isEmpty() && now - stamps.peekFirst() > ONE_MINUTE_NANOS)
            stamps.pollFirst();
    }

    public record RiskSnapshot(boolean circuitBreakerTripped, double grossNotional,
                               double maxGrossNotional, double dailyPnl, double dailyLossLimit,
                               Map<String, Double> positionUtilisation,
                               Map<String, Integer> clientOrderRates) {}
}
