package com.fixprice.engine;

/**
 * Market-making risk settings, in base currency units.
 *
 * @param maxPosition        hard limit: client trades that would take us past it are rejected
 * @param hedgeThreshold     auto-hedge when the position goes beyond this
 * @param maxHedgeClip       largest single hedge order to an LP
 * @param maxClientOrder     largest single client order (base currency)
 * @param maxSkewPips        price skew at a full position
 * @param hedgeSlippagePips  how far past the best LP price a hedge order's limit may go
 * @param maxGrossNotional   total gross notional across all pairs before new orders are rejected
 * @param dailyLossLimitUsd  circuit breaker trips when total P&L drops below this
 * @param maxClientNotional  per-client notional limit per trade (qty * price)
 * @param maxOrdersPerMinute rate limit per client
 */
public record RiskLimits(double maxPosition, double hedgeThreshold, double maxHedgeClip,
                         double maxClientOrder, double maxSkewPips, double hedgeSlippagePips,
                         double maxGrossNotional, double dailyLossLimitUsd,
                         double maxClientNotional, int maxOrdersPerMinute) {

    public static RiskLimits defaults() {
        return new RiskLimits(20_000_000, 5_000_000, 5_000_000, 10_000_000, 1.5, 0.5,
                100_000_000, -50_000, 10_000_000, 60);
    }
}
