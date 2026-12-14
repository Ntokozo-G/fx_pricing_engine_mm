package com.fixprice.engine.pricing;

/**
 * The plug-in point for pricing logic. The engine calls it on its own thread for every client and
 * pair it publishes. A client firm can supply its own implementation; the built-in ones are
 * {@link TieredMarkupPricer} and {@link InventorySkewPricer}.
 */
@FunctionalInterface
public interface Pricer {
    /** A two-way price for this client, or null to stop quoting (pull the price). */
    ClientQuote price(PricingContext ctx);
}
