package com.fixprice.lp;

import com.fixprice.common.Instrument;
import com.fixprice.fix.FixAcceptor;
import com.fixprice.fix.FixApplication;
import com.fixprice.fix.FixConnection;
import com.fixprice.fix.FixMessage;
import com.fixprice.fix.Log;
import com.fixprice.fix.SessionConfig;
import com.fixprice.fix.Tags;
import com.fixprice.fix.Tags.MsgType;
import com.fixprice.fix.UtcClock;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Several simulated liquidity providers behind one FIX port.
 *
 * <p>Each LP streams two-way prices (MarketDataSnapshot, 35=W) around a shared random-walk market,
 * with its own spread and a little noise, and answers orders (NewOrderSingle, 35=D) after a
 * last-look hold: it fills if the order's limit price is still good against its current price,
 * otherwise rejects, and also rejects a share of orders at random, as real LPs do.
 */
public final class LiquidityProviderSimulator implements FixApplication, AutoCloseable {

    private record Subscription(String reqId, List<String> symbols) {}
    private record Quote(double bid, double ask) {}

    private final MarketModel market;
    private final Map<String, LpProfile> profiles = new HashMap<>();
    private final FixAcceptor acceptor;
    private final Map<FixConnection, List<Subscription>> subscriptions = new ConcurrentHashMap<>();
    private final Map<String, Quote> lastQuotes = new ConcurrentHashMap<>(); // "LP|symbol"
    private final Map<String, Double> lpBias = new ConcurrentHashMap<>();     // slowly wandering offset per LP|symbol
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2, r -> {
        Thread t = new Thread(r, "lp-sim");
        t.setDaemon(true);
        return t;
    });
    private final AtomicLong ids = new AtomicLong();
    private final long tickMillis;

    // Counters, for the demo summary
    public final AtomicLong ordersReceived = new AtomicLong();
    public final AtomicLong ordersFilled = new AtomicLong();
    public final AtomicLong ordersRejected = new AtomicLong();

    public LiquidityProviderSimulator(int port, String clientCompId, MarketModel market, LpProfile[] lps, long tickMillis) {
        this.market = market;
        this.tickMillis = tickMillis;
        List<SessionConfig> configs = new ArrayList<>();
        for (LpProfile p : lps) {
            profiles.put(p.name(), p);
            configs.add(SessionConfig.acceptor(p.name(), clientCompId));
        }
        this.acceptor = new FixAcceptor(port, configs, this);
    }

    public LiquidityProviderSimulator start() throws IOException {
        acceptor.start();
        scheduler.scheduleAtFixedRate(this::tick, tickMillis, tickMillis, TimeUnit.MILLISECONDS);
        return this;
    }

    public int port() { return acceptor.localPort(); }

    public MarketModel market() { return market; }

    // ------------------------------------------------------------ FIX callbacks

    @Override
    public void onMessage(FixConnection conn, FixMessage m) {
        switch (m.msgType()) {
            case MsgType.MARKET_DATA_REQUEST -> onMarketDataRequest(conn, m);
            case MsgType.NEW_ORDER_SINGLE -> onOrder(conn, m);
            default -> Log.debug(lp(conn), "ignoring " + m.msgType());
        }
    }

    @Override
    public void onLogout(FixConnection conn, String reason) {
        subscriptions.remove(conn);
    }

    private void onMarketDataRequest(FixConnection conn, FixMessage m) {
        String reqId = m.get(Tags.MD_REQ_ID);
        String type = m.get(Tags.SUBSCRIPTION_REQUEST_TYPE);
        if ("2".equals(type)) { // unsubscribe
            subscriptions.getOrDefault(conn, List.of()).removeIf(s -> s.reqId().equals(reqId));
            return;
        }
        List<String> symbols = new ArrayList<>();
        for (FixMessage.Field f : m.fields()) if (f.tag() == Tags.SYMBOL) symbols.add(f.value());
        List<String> unknown = symbols.stream().filter(s -> !market.instruments().containsKey(s)).toList();
        if (!unknown.isEmpty() || symbols.isEmpty()) {
            conn.send(FixMessage.of(MsgType.MARKET_DATA_REQUEST_REJECT)
                    .add(Tags.MD_REQ_ID, reqId)
                    .add(Tags.MD_REQ_REJ_REASON, 0)
                    .add(Tags.TEXT, "unknown symbol " + unknown));
            return;
        }
        subscriptions.computeIfAbsent(conn, c -> new CopyOnWriteArrayList<>()).add(new Subscription(reqId, symbols));
        Log.info(lp(conn), "streaming " + symbols + " to " + conn.counterparty());
    }

    private void onOrder(FixConnection conn, FixMessage m) {
        ordersReceived.incrementAndGet();
        LpProfile p = profiles.get(conn.config().senderCompId());
        // Last look: hold, then decide against the price at that moment.
        scheduler.schedule(() -> decide(conn, p, m), p.holdMillis(), TimeUnit.MILLISECONDS);
    }

    private void decide(FixConnection conn, LpProfile p, FixMessage order) {
        String symbol = order.get(Tags.SYMBOL);
        boolean buy = Tags.SIDE_BUY.equals(order.get(Tags.SIDE));
        double qty = order.getDouble(Tags.ORDER_QTY, 0);
        double limit = order.getDouble(Tags.PRICE, Double.NaN);
        Quote q = lastQuotes.get(p.name() + "|" + symbol);

        String rejectReason = null;
        if (q == null) rejectReason = "no price";
        else if (qty <= 0 || qty > p.maxOrderSize()) rejectReason = "size outside limits";
        else if (Double.isNaN(limit)) rejectReason = "limit price required";
        else if (buy && limit < q.ask() || !buy && limit > q.bid()) rejectReason = "price moved";
        else if (market.uniform() < p.rejectPct()) rejectReason = "last look reject";

        Instrument inst = market.instruments().get(symbol);
        FixMessage er = FixMessage.of(MsgType.EXECUTION_REPORT)
                .add(Tags.ORDER_ID, p.name() + "-" + ids.incrementAndGet())
                .add(Tags.EXEC_ID, p.name() + "-X" + ids.incrementAndGet())
                .add(Tags.CL_ORD_ID, order.get(Tags.CL_ORD_ID))
                .add(Tags.SYMBOL, symbol)
                .add(Tags.SIDE, order.get(Tags.SIDE))
                .add(Tags.ORDER_QTY, order.get(Tags.ORDER_QTY));
        if (rejectReason == null) {
            double px = buy ? q.ask() : q.bid(); // fill at our current price: never worse than the limit
            er.add(Tags.EXEC_TYPE, "F").add(Tags.ORD_STATUS, "2")
              .add(Tags.LAST_QTY, order.get(Tags.ORDER_QTY)).add(Tags.LAST_PX, inst.format(px))
              .add(Tags.CUM_QTY, order.get(Tags.ORDER_QTY)).add(Tags.LEAVES_QTY, 0)
              .add(Tags.AVG_PX, inst.format(px));
            ordersFilled.incrementAndGet();
        } else {
            er.add(Tags.EXEC_TYPE, "8").add(Tags.ORD_STATUS, "8")
              .add(Tags.CUM_QTY, 0).add(Tags.LEAVES_QTY, 0).add(Tags.AVG_PX, 0)
              .add(Tags.TEXT, rejectReason);
            ordersRejected.incrementAndGet();
        }
        er.add(Tags.TRANSACT_TIME, UtcClock.now());
        conn.send(er);
    }

    // ------------------------------------------------------------ price streaming

    private void tick() {
        try {
            market.step(tickMillis);
            for (LpProfile p : profiles.values()) {
                for (Instrument inst : market.instruments().values()) {
                    String key = p.name() + "|" + inst.symbol();
                    // Each LP's view wanders around the true mid (mean-reverting noise).
                    double bias = lpBias.getOrDefault(key, 0.0) * 0.9 + 0.1 * p.noisePips() * market.gaussian();
                    lpBias.put(key, bias);
                    double mid = market.mid(inst.symbol()) + bias * inst.pipSize();
                    double half = p.spreadPips() / 2 * inst.pipSize();
                    lastQuotes.put(key, new Quote(inst.round(mid - half), inst.round(mid + half)));
                }
            }
            subscriptions.forEach(this::publish);
        } catch (RuntimeException e) {
            Log.warn("lp-sim", "tick failed: " + e);
        }
    }

    private void publish(FixConnection conn, List<Subscription> subs) {
        String lp = conn.config().senderCompId();
        for (Subscription s : subs) {
            for (String symbol : s.symbols()) {
                Quote q = lastQuotes.get(lp + "|" + symbol);
                if (q == null) continue;
                Instrument inst = market.instruments().get(symbol);
                double size = profiles.get(lp).maxOrderSize();
                long n = ids.incrementAndGet();
                conn.send(FixMessage.of(MsgType.MARKET_DATA_SNAPSHOT)
                        .add(Tags.MD_REQ_ID, s.reqId())
                        .add(Tags.SYMBOL, symbol)
                        .add(Tags.NO_MD_ENTRIES, 2)
                        .add(Tags.MD_ENTRY_TYPE, 0).add(Tags.MD_ENTRY_PX, inst.format(q.bid()))
                        .add(Tags.MD_ENTRY_SIZE, (long) size).add(Tags.MD_ENTRY_ID, lp + "-B" + n)
                        .add(Tags.MD_ENTRY_TYPE, 1).add(Tags.MD_ENTRY_PX, inst.format(q.ask()))
                        .add(Tags.MD_ENTRY_SIZE, (long) size).add(Tags.MD_ENTRY_ID, lp + "-A" + n));
            }
        }
    }

    private static String lp(FixConnection c) { return c.config().senderCompId(); }

    @Override public void close() {
        scheduler.shutdownNow();
        acceptor.close();
    }

    /** Run standalone: java ... LiquidityProviderSimulator [port] */
    public static void main(String[] args) throws Exception {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 9880;
        MarketModel market = new MarketModel(Instrument.DEFAULTS, 0.10, 300, System.nanoTime());
        new LiquidityProviderSimulator(port, "ENGINE", market, LpProfile.defaults(), 100).start();
        Thread.currentThread().join();
    }
}
