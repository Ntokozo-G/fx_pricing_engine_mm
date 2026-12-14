package com.fixprice.engine.pricing;

/** A pricing tier: how many pips we add on each side of the market for this client. */
public record ClientTier(String name, double markupPips) {
    public static final ClientTier PLATINUM = new ClientTier("PLATINUM", 0.2);
    public static final ClientTier GOLD = new ClientTier("GOLD", 0.5);
    public static final ClientTier SILVER = new ClientTier("SILVER", 1.0);
}
