package com.fixprice.engine.pricing;

import com.fixprice.common.Instrument;
import java.util.HashMap;
import java.util.Map;

/**
 * Protects the market maker from latency arbitrage by rejecting client orders where the market
 * has moved in the client's favor beyond a pip threshold since the quote was sent.
 * Engine-loop only.
 */
public final class LastLookSimulator {
    private static final double THRESHOLD_PIPS = 0.5;

    private record SentQuote(double bid, double ask) {}

    private final Map<String, SentQuote> sentPrices = new HashMap<>();

    public void recordSentPrice(String client, String symbol, double bid, double ask) {
        sentPrices.put(client + "|" + symbol, new SentQuote(bid, ask));
    }

    public boolean shouldReject(String client, String symbol, boolean clientBuys,
                                double currentBid, double currentAsk, Instrument inst) {
        SentQuote sent = sentPrices.get(client + "|" + symbol);
        if (sent == null) return false;

        double threshold = THRESHOLD_PIPS * inst.pipSize();
        if (clientBuys) {
            double sentAsk = sent.ask();
            double improvement = sentAsk - currentAsk;
            return improvement > threshold;
        } else {
            double sentBid = sent.bid();
            double improvement = currentBid - sentBid;
            return improvement > threshold;
        }
    }

    public void removeClient(String client) {
        sentPrices.keySet().removeIf(k -> k.startsWith(client + "|"));
    }
}
