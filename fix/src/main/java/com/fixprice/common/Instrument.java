package com.fixprice.common;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A currency pair.
 *
 * @param pipSize   0.0001 for most pairs, 0.01 for JPY pairs
 * @param decimals  digits quoted (pips plus one "pipette" digit)
 * @param startMid  starting mid for the simulators (simulated, not live market levels)
 */
public record Instrument(String symbol, double pipSize, int decimals, double startMid) {

    public String base() { return symbol.substring(0, 3); }
    public String quote() { return symbol.substring(4, 7); }

    public double round(double px) {
        return BigDecimal.valueOf(px).setScale(decimals, RoundingMode.HALF_EVEN).doubleValue();
    }

    public String format(double px) {
        return BigDecimal.valueOf(px).setScale(decimals, RoundingMode.HALF_EVEN).toPlainString();
    }

    /** Convert an amount in this pair's quote currency to USD, given the pair's mid. */
    public double quoteToUsd(double amountInQuote, double mid) {
        if (quote().equals("USD")) return amountInQuote;
        if (base().equals("USD")) return amountInQuote / mid;
        throw new IllegalStateException("no USD conversion for " + symbol);
    }

    public static final Map<String, Instrument> DEFAULTS = new LinkedHashMap<>();

    static {
        for (Instrument i : new Instrument[] {
                new Instrument("EUR/USD", 0.0001, 5, 1.08500),
                new Instrument("GBP/USD", 0.0001, 5, 1.27000),
                new Instrument("USD/JPY", 0.01, 3, 150.200),
                new Instrument("USD/ZAR", 0.0001, 5, 18.10000),
        }) {
            DEFAULTS.put(i.symbol(), i);
        }
    }
}
