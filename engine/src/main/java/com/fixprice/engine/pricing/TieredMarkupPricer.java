package com.fixprice.engine.pricing;

/** Best LP bid and ask, widened by the client's tier markup on each side. */
public final class TieredMarkupPricer implements Pricer {
    @Override
    public ClientQuote price(PricingContext ctx) {
        double m = ctx.tier().markupPips() * ctx.pip();
        return new ClientQuote(ctx.bestBid() - m, ctx.bestAsk() + m);
    }
}
