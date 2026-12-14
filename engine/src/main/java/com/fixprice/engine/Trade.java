package com.fixprice.engine;

import java.time.Instant;

/**
 * One fill, from our side.
 *
 * @param kind         CLIENT (we traded with a client) or HEDGE (we traded with an LP)
 * @param weBuy        true if we bought the base currency
 * @param counterparty client or LP CompID
 */
public record Trade(Instant time, Kind kind, String counterparty, String orderId, String symbol,
                    boolean weBuy, double qty, double price) {
    public enum Kind { CLIENT, HEDGE }

    public double signedQty() { return weBuy ? qty : -qty; }
}
