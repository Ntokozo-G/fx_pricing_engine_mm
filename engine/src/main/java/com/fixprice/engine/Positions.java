package com.fixprice.engine;

import com.fixprice.common.Instrument;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Net position, average price and P&L per pair, using average cost. Engine-loop only.
 * P&L is kept in each pair's quote currency and converted to USD for totals.
 */
public final class Positions {

    public static final class Position {
        final Instrument instrument;
        double qty;          // base currency, + long / - short
        double avgPx;
        double realizedQuote;
        double grossTraded;  // base currency volume

        Position(Instrument instrument) { this.instrument = instrument; }

        void apply(double signedQty, double px) {
            grossTraded += Math.abs(signedQty);
            if (qty == 0 || Math.signum(qty) == Math.signum(signedQty)) {
                avgPx = (avgPx * Math.abs(qty) + px * Math.abs(signedQty)) / (Math.abs(qty) + Math.abs(signedQty));
                qty += signedQty;
                return;
            }
            double closing = Math.min(Math.abs(qty), Math.abs(signedQty));
            realizedQuote += closing * (px - avgPx) * Math.signum(qty);
            double newQty = qty + signedQty;
            if (Math.abs(newQty) < 1e-6) { qty = 0; avgPx = 0; }
            else if (Math.signum(newQty) != Math.signum(qty)) { qty = newQty; avgPx = px; }
            else { qty = newQty; }
        }

        public double qty() { return qty; }
        public double avgPx() { return avgPx; }
        public double realizedQuote() { return realizedQuote; }
        public double unrealizedQuote(double mid) { return qty * (mid - avgPx); }
        public double grossTraded() { return grossTraded; }
    }

    private final Map<String, Position> positions = new LinkedHashMap<>();

    public Positions(Map<String, Instrument> instruments) {
        instruments.values().forEach(i -> positions.put(i.symbol(), new Position(i)));
    }

    /** Record a trade from our side: +qty when we buy base currency, -qty when we sell. */
    public void apply(String symbol, double signedQty, double px) {
        positions.get(symbol).apply(signedQty, px);
    }

    public double qty(String symbol) { return positions.get(symbol).qty; }

    public Position get(String symbol) { return positions.get(symbol); }

    public Map<String, Position> all() { return positions; }
}
