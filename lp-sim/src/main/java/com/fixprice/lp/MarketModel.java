package com.fixprice.lp;

import com.fixprice.common.Instrument;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The "true" market every simulated LP prices around: one mid per pair, moving as a random walk
 * (geometric Brownian motion). Time is sped up so prices move visibly in a short demo.
 */
public final class MarketModel {
    private final Map<String, Instrument> instruments;
    private final Map<String, Double> mids = new ConcurrentHashMap<>();
    private final double annualVol;
    private final double speedUp;
    private final Random random;

    /**
     * @param annualVol e.g. 0.10 for 10% a year
     * @param speedUp   time acceleration; 1 = real time
     */
    public MarketModel(Map<String, Instrument> instruments, double annualVol, double speedUp, long seed) {
        this.instruments = instruments;
        this.annualVol = annualVol;
        this.speedUp = speedUp;
        this.random = new Random(seed);
        instruments.values().forEach(i -> mids.put(i.symbol(), i.startMid()));
    }

    public Map<String, Instrument> instruments() { return instruments; }

    public double mid(String symbol) { return mids.get(symbol); }

    /** Advance every pair by dtMillis of (accelerated) time. */
    public synchronized void step(long dtMillis) {
        double years = dtMillis / 1000.0 / (365.0 * 24 * 3600) * speedUp;
        double sd = annualVol * Math.sqrt(years);
        for (Map.Entry<String, Double> e : mids.entrySet()) {
            e.setValue(e.getValue() * Math.exp(sd * random.nextGaussian() - 0.5 * sd * sd));
        }
    }

    /** Move a pair by a number of pips at once (to test how the engine copes with a jump). */
    public void jump(String symbol, double pips) {
        mids.computeIfPresent(symbol, (s, m) -> m + pips * instruments.get(s).pipSize());
    }

    public synchronized double gaussian() { return random.nextGaussian(); }

    public synchronized double uniform() { return random.nextDouble(); }
}
