package com.fixprice.engine.pricing;

import com.fixprice.common.Instrument;
import com.fixprice.engine.RiskLimits;

/**
 * Everything a pricer may use.
 *
 * @param bestBid    best bid across LPs
 * @param bestAsk    best ask across LPs
 * @param position   our current position in the pair's base currency (positive = long)
 * @param volatility recent price volatility in pips
 */
public record PricingContext(
        Instrument instrument,
        String clientId,
        ClientTier tier,
        double bestBid,
        double bestAsk,
        int lpCount,
        double position,
        RiskLimits limits,
        double volatility) {

    public PricingContext(Instrument instrument, String clientId, ClientTier tier,
                          double bestBid, double bestAsk, int lpCount, double position,
                          RiskLimits limits) {
        this(instrument, clientId, tier, bestBid, bestAsk, lpCount, position, limits, 0);
    }

    public double mid() { return (bestBid + bestAsk) / 2; }
    public double pip() { return instrument.pipSize(); }
}
