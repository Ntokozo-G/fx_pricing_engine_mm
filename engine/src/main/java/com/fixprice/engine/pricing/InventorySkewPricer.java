package com.fixprice.engine.pricing;

/**
 * The market maker's skew: shifts another pricer's quote against our position, so the flow we
 * attract reduces our risk. Long the pair: both sides move down, so clients buy from us more and
 * sell to us less. Short: both sides move up. Full position limit = full skew.
 */
public final class InventorySkewPricer implements Pricer {
    private final Pricer inner;

    public InventorySkewPricer(Pricer inner) {
        this.inner = inner;
    }

    @Override
    public ClientQuote price(PricingContext ctx) {
        ClientQuote q = inner.price(ctx);
        if (q == null) return null;
        double utilisation = Math.max(-1, Math.min(1, ctx.position() / ctx.limits().maxPosition()));
        double skew = -utilisation * ctx.limits().maxSkewPips() * ctx.pip();
        return new ClientQuote(q.bid() + skew, q.ask() + skew);
    }
}
