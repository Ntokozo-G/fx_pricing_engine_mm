package com.fixprice.engine.pricing;

/**
 * Decorator that widens the spread when volatility is elevated, protecting the market maker
 * from quoting tight in a fast market.
 */
public final class VolatilityWidenPricer implements Pricer {
    private static final double THRESHOLD_PIPS = 2.0;
    private static final double SCALE = 0.5;
    private static final double MAX_EXTRA_PIPS = 3.0;

    private final Pricer inner;
    private final VolatilityTracker tracker;

    public VolatilityWidenPricer(Pricer inner, VolatilityTracker tracker) {
        this.inner = inner;
        this.tracker = tracker;
    }

    @Override
    public ClientQuote price(PricingContext ctx) {
        ClientQuote q = inner.price(ctx);
        if (q == null) return null;
        double vol = ctx.volatility();
        double extraPips = Math.min(MAX_EXTRA_PIPS, Math.max(0, (vol - THRESHOLD_PIPS) * SCALE));
        if (extraPips <= 0) return q;
        double extra = extraPips * ctx.pip();
        return new ClientQuote(q.bid() - extra, q.ask() + extra);
    }
}
