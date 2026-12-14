package com.fixprice.lp;

/**
 * How one simulated liquidity provider behaves.
 *
 * @param name         its FIX CompID
 * @param spreadPips   width of its quotes
 * @param noisePips    how far its mid wanders from the true mid (so LPs disagree a little)
 * @param rejectPct    chance of rejecting an order on last look even if the price is fine (0..1)
 * @param holdMillis   last-look hold time before deciding
 * @param maxOrderSize largest order it fills, in base currency
 */
public record LpProfile(String name, double spreadPips, double noisePips, double rejectPct,
                        long holdMillis, double maxOrderSize) {

    public static LpProfile[] defaults() {
        return new LpProfile[] {
                new LpProfile("LP_ALPHA", 0.8, 0.3, 0.02, 20, 20_000_000),
                new LpProfile("LP_BETA", 1.0, 0.4, 0.05, 50, 10_000_000),
                new LpProfile("LP_GAMMA", 1.4, 0.6, 0.10, 100, 50_000_000),
        };
    }
}
