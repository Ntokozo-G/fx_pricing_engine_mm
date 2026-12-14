package com.fixprice.engine;

import com.fixprice.common.Instrument;
import com.fixprice.engine.pricing.LastLookSimulator;
import com.fixprice.engine.pricing.VolatilityTracker;
import com.fixprice.engine.pricing.VolatilityWidenPricer;
import com.fixprice.engine.pricing.InventorySkewPricer;
import com.fixprice.engine.pricing.TieredMarkupPricer;
import com.fixprice.fix.Log;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The FX pricing engine and market maker.
 *
 * <pre>
 *  LPs --FIX--> LpGateway --> AggregatedBook --> Pricer --> ClientGateway --FIX--> clients
 *                  ^                                            |
 *                  |                                   client fills (principal)
 *                  +------------- AutoHedger <-- Positions <----+
 * </pre>
 *
 * All business state lives on one {@link EngineLoop} thread.
 */
public final class PricingEngine implements AutoCloseable {
    private final EngineConfig config;
    private final EngineLoop loop = new EngineLoop();
    private final AggregatedBook book;
    private final Positions positions;
    private final List<Trade> blotter = new ArrayList<>();
    private final RiskManager riskManager;
    private final VolatilityTracker volatilityTracker;
    private final LastLookSimulator lastLook;
    private final LpGateway lps;
    private final ClientGateway clients;
    private final AutoHedger hedger;
    private final TradeJournal journal;
    private final AuditLog audit;

    public PricingEngine(EngineConfig config) {
        this(config, (Path) null);
    }

    public PricingEngine(EngineConfig config, Path dataDir) {
        this.volatilityTracker = new VolatilityTracker(50);
        this.lastLook = new LastLookSimulator();
        this.config = config.withPricer(
                new VolatilityWidenPricer(
                        new InventorySkewPricer(new TieredMarkupPricer()),
                        volatilityTracker));
        this.book = new AggregatedBook(this.config.staleMillis());
        this.positions = new Positions(this.config.instruments());
        this.riskManager = new RiskManager(this.config.limits(), positions, book, this.config.instruments());
        this.hedger = new AutoHedger(this);
        this.lps = new LpGateway(this);
        this.clients = new ClientGateway(this);

        TradeJournal j = null;
        AuditLog a = null;
        if (dataDir != null) {
            try {
                j = TradeJournal.load(dataDir.resolve("trades.csv"));
                List<Trade> history = j.replay();
                for (Trade t : history) {
                    blotter.add(t);
                    positions.apply(t.symbol(), t.signedQty(), t.price());
                }
                if (!history.isEmpty()) {
                    Log.info("engine", "replayed " + history.size() + " trades from journal");
                }
            } catch (IOException e) {
                Log.warn("engine", "failed to open trade journal: " + e.getMessage());
            }
            try {
                a = new AuditLog(dataDir.resolve("audit.log"));
            } catch (IOException e) {
                Log.warn("engine", "failed to open audit log: " + e.getMessage());
            }
        }
        this.journal = j;
        this.audit = a;
    }

    public PricingEngine start() throws IOException {
        lps.start();
        clients.start();
        loop.every(config.publishMillis(), clients::publishAll);
        loop.every(100, clients::checkWorkingOrders);
        loop.every(250, hedger::checkAll);
        loop.every(1000, this::checkRisk);
        loop.every(500, this::updateVolatility);
        Log.info("engine", "started; clients connect on port " + clients.port());
        return this;
    }

    public int clientPort() { return clients.port(); }
    public boolean lpsConnected() { return lps.allLoggedOn(); }

    EngineConfig config() { return config; }
    EngineLoop loop() { return loop; }
    AggregatedBook book() { return book; }
    Positions positions() { return positions; }
    AutoHedger hedger() { return hedger; }
    LpGateway lps() { return lps; }
    RiskManager riskManager() { return riskManager; }
    VolatilityTracker volatilityTracker() { return volatilityTracker; }
    LastLookSimulator lastLook() { return lastLook; }

    public Map<String, Double> volatilitySnapshot() {
        return loop.call(() -> {
            Map<String, Double> vol = new LinkedHashMap<>();
            for (String symbol : config.instruments().keySet()) {
                vol.put(symbol, volatilityTracker.volatility(symbol));
            }
            return vol;
        });
    }

    public Map<String, SmartOrderRouter.LpScore> lpScoreSnapshot() {
        return loop.call(() -> hedger.router().lpScores());
    }

    public List<WorkingOrder> workingOrdersSnapshot() {
        return loop.call(() -> clients.orderBook().snapshot());
    }

    private final java.util.concurrent.ConcurrentLinkedQueue<java.util.function.Consumer<Trade>> tradeListeners = new java.util.concurrent.ConcurrentLinkedQueue<>();

    public void addTradeListener(java.util.function.Consumer<Trade> listener) {
        tradeListeners.add(listener);
    }

    TradeJournal journal() { return journal; }
    AuditLog audit() { return audit; }

    /** Book a fill: blotter, position, and journal. Engine-loop only. */
    void record(Trade t) {
        blotter.add(t);
        positions.apply(t.symbol(), t.signedQty(), t.price());
        if (journal != null) journal.record(t);
        for (var l : tradeListeners) { try { l.accept(t); } catch (Exception ignored) {} }
    }

    private void updateVolatility() {
        long now = System.nanoTime();
        for (Map.Entry<String, Instrument> e : config.instruments().entrySet()) {
            AggregatedBook.Best best = book.best(e.getKey(), now);
            if (best != null) {
                volatilityTracker.update(e.getKey(), best.mid(), e.getValue().pipSize());
            }
        }
    }

    private void checkRisk() {
        double totalPnl = 0;
        long now = System.nanoTime();
        for (Map.Entry<String, Positions.Position> e : positions.all().entrySet()) {
            String s = e.getKey();
            Instrument inst = config.instruments().get(s);
            AggregatedBook.Best best = book.best(s, now);
            double mid = best != null ? best.mid() : inst.startMid();
            Positions.Position p = e.getValue();
            totalPnl += inst.quoteToUsd(p.realizedQuote() + p.unrealizedQuote(mid), mid);
        }
        riskManager.checkCircuitBreaker(totalPnl);
    }

    public RiskManager.RiskSnapshot riskSnapshot() {
        return loop.call(riskManager::snapshot);
    }

    // ------------------------------------------------------------ reporting

    public record PositionView(String symbol, double qty, double avgPx, double mid,
                               double realizedUsd, double unrealizedUsd, double grossTraded) {}

    public record Snapshot(Map<String, PositionView> positions, List<Trade> blotter,
                           long clientOrders, long clientFills, long clientRejects, Map<String, Long> clientRejectReasons,
                           long quotesSent, long hedgesSent, long hedgesFilled, long hedgesRejected, long hedgesTimedOut) {
        public double totalPnlUsd() {
            return positions.values().stream().mapToDouble(p -> p.realizedUsd() + p.unrealizedUsd()).sum();
        }
    }

    public Snapshot snapshot() {
        return loop.call(() -> {
            long now = System.nanoTime();
            Map<String, PositionView> views = new LinkedHashMap<>();
            for (Map.Entry<String, Positions.Position> e : positions.all().entrySet()) {
                String s = e.getKey();
                Instrument inst = config.instruments().get(s);
                AggregatedBook.Best best = book.best(s, now);
                double mid = best != null ? best.mid() : inst.startMid();
                Positions.Position p = e.getValue();
                views.put(s, new PositionView(s, p.qty(), p.avgPx(), mid,
                        inst.quoteToUsd(p.realizedQuote(), mid), inst.quoteToUsd(p.unrealizedQuote(mid), mid),
                        p.grossTraded()));
            }
            return new Snapshot(views, List.copyOf(blotter),
                    clients.ordersReceived, clients.ordersFilled, clients.ordersRejected,
                    new LinkedHashMap<>(clients.rejectReasons), clients.quotesSent,
                    hedger.hedgesSent, hedger.hedgesFilled, hedger.hedgesRejected, hedger.hedgesTimedOut);
        });
    }

    public record LpQuote(String lp, String symbol, double bid, double ask, long ageMillis) {}

    public Map<String, Map<String, LpQuote>> bookSnapshot() {
        return loop.call(() -> {
            long now = System.nanoTime();
            Map<String, Map<String, LpQuote>> result = new LinkedHashMap<>();
            for (var se : book.raw().entrySet()) {
                Map<String, LpQuote> lpQuotes = new LinkedHashMap<>();
                for (var le : se.getValue().entrySet()) {
                    AggregatedBook.Top t = le.getValue();
                    lpQuotes.put(le.getKey(), new LpQuote(le.getKey(), se.getKey(), t.bid(), t.ask(), (now - t.nanos()) / 1_000_000));
                }
                result.put(se.getKey(), lpQuotes);
            }
            return result;
        });
    }

    public Map<String, Boolean> lpStatuses() {
        return loop.call(lps::statuses);
    }

    public List<String> lpNames() { return config.lpNames(); }

    /** Print positions and P&L. */
    public void report() {
        Snapshot s = snapshot();
        StringBuilder sb = new StringBuilder("\n  pair        position        avg px        mid     P&L USD\n");
        s.positions().values().forEach(p -> sb.append(String.format("  %-8s %,14.0f %12.5f %10.5f %,11.2f%n",
                p.symbol(), p.qty(), p.avgPx(), p.mid(), p.realizedUsd() + p.unrealizedUsd())));
        sb.append(String.format("  client orders %d (filled %d, rejected %d)  hedges %d (filled %d, rejected %d)  total P&L USD %,.2f",
                s.clientOrders(), s.clientFills(), s.clientRejects(), s.hedgesSent(), s.hedgesFilled(),
                s.hedgesRejected(), s.totalPnlUsd()));
        Log.info("engine", sb.toString());
    }

    @Override public void close() {
        clients.close();
        lps.close();
        loop.close();
        if (journal != null) journal.close();
        if (audit != null) audit.close();
    }

    /** Run standalone: java ... PricingEngine [lpPort] [clientPort] */
    public static void main(String[] args) throws Exception {
        int lpPort = args.length > 0 ? Integer.parseInt(args[0]) : 9880;
        int clientPort = args.length > 1 ? Integer.parseInt(args[1]) : 9876;
        PricingEngine engine = new PricingEngine(EngineConfig.defaults(lpPort, clientPort)).start();
        while (true) {
            Thread.sleep(5000);
            engine.report();
        }
    }
}
