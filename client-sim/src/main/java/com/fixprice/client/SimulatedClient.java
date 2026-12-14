package com.fixprice.client;

import com.fixprice.common.Instrument;
import com.fixprice.fix.FixApplication;
import com.fixprice.fix.FixConnection;
import com.fixprice.fix.FixInitiator;
import com.fixprice.fix.FixMessage;
import com.fixprice.fix.Log;
import com.fixprice.fix.SessionConfig;
import com.fixprice.fix.Tags;
import com.fixprice.fix.Tags.MsgType;
import com.fixprice.fix.UtcClock;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A simulated client of the engine, as a bank's or broker's FIX client would be: logs on,
 * subscribes to prices, and now and then trades on the price it sees, sending a limit order at
 * that price. Some orders arrive after the price has moved and get rejected, as in real life.
 */
public final class SimulatedClient implements FixApplication, AutoCloseable {
    public record Quote(double bid, double ask, long nanos) {}

    private final String clientId;
    private final FixInitiator initiator;
    private final Map<String, Instrument> instruments;
    private final Map<String, Quote> quotes = new ConcurrentHashMap<>();
    private final Map<String, Double> position = new ConcurrentHashMap<>();
    private final ScheduledExecutorService trader = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "client-trader");
        t.setDaemon(true);
        return t;
    });
    private final Random random;
    private final long tradeEveryMillis;
    private final double[] sizes;
    private final AtomicLong clOrdSeq = new AtomicLong();
    private final Set<String> workingClOrdIds = ConcurrentHashMap.newKeySet();

    public final AtomicLong quotesReceived = new AtomicLong();
    public final AtomicLong ordersSent = new AtomicLong();
    public final AtomicLong fills = new AtomicLong();
    public final AtomicLong rejects = new AtomicLong();

    public SimulatedClient(String clientId, String host, int port, Map<String, Instrument> instruments,
                           long tradeEveryMillis, double[] sizes, long seed) {
        this.clientId = clientId;
        this.instruments = instruments;
        this.tradeEveryMillis = tradeEveryMillis;
        this.sizes = sizes;
        this.random = new Random(seed);
        this.initiator = new FixInitiator(host, port, SessionConfig.initiator(clientId, "ENGINE", 30), this);
    }

    public SimulatedClient start() {
        initiator.start();
        if (tradeEveryMillis > 0) {
            trader.scheduleAtFixedRate(this::maybeTrade, tradeEveryMillis, tradeEveryMillis, TimeUnit.MILLISECONDS);
        }
        return this;
    }

    public String id() { return clientId; }
    public FixInitiator initiator() { return initiator; }
    public boolean isLoggedOn() { return initiator.isLoggedOn(); }
    public Quote quote(String symbol) { return quotes.get(symbol); }
    public Map<String, Double> positions() { return Map.copyOf(position); }

    /** Stop trading but stay connected. */
    public void stopTrading() { trader.shutdownNow(); }

    @Override
    public void onLogon(FixConnection conn) {
        List<String> symbols = List.copyOf(instruments.keySet());
        FixMessage req = FixMessage.of(MsgType.MARKET_DATA_REQUEST)
                .add(Tags.MD_REQ_ID, clientId + "-MD")
                .add(Tags.SUBSCRIPTION_REQUEST_TYPE, 1)
                .add(Tags.MARKET_DEPTH, 1)
                .add(Tags.NO_MD_ENTRY_TYPES, 2).add(Tags.MD_ENTRY_TYPE, 0).add(Tags.MD_ENTRY_TYPE, 1)
                .add(Tags.NO_RELATED_SYM, symbols.size());
        symbols.forEach(s -> req.add(Tags.SYMBOL, s));
        conn.send(req);
    }

    @Override
    public void onMessage(FixConnection conn, FixMessage m) {
        switch (m.msgType()) {
            case MsgType.MARKET_DATA_SNAPSHOT -> {
                double bid = Double.NaN, ask = Double.NaN;
                String type = null;
                for (FixMessage.Field f : m.fields()) {
                    if (f.tag() == Tags.MD_ENTRY_TYPE) type = f.value();
                    else if (f.tag() == Tags.MD_ENTRY_PX) {
                        if ("0".equals(type)) bid = Double.parseDouble(f.value());
                        else if ("1".equals(type)) ask = Double.parseDouble(f.value());
                    }
                }
                quotes.put(m.get(Tags.SYMBOL), new Quote(bid, ask, System.nanoTime()));
                quotesReceived.incrementAndGet();
            }
            case MsgType.EXECUTION_REPORT -> {
                String ordStatus = m.get(Tags.ORD_STATUS);
                if ("2".equals(ordStatus)) {
                    fills.incrementAndGet();
                    double q = m.getDouble(Tags.LAST_QTY, 0);
                    double signed = Tags.SIDE_BUY.equals(m.get(Tags.SIDE)) ? q : -q;
                    position.merge(m.get(Tags.SYMBOL), signed, Double::sum);
                } else if ("0".equals(ordStatus)) {
                    Log.debug(clientId, "order " + m.get(Tags.CL_ORD_ID) + " acknowledged (working)");
                    workingClOrdIds.add(m.get(Tags.CL_ORD_ID));
                } else if ("4".equals(ordStatus)) {
                    workingClOrdIds.remove(m.get(Tags.CL_ORD_ID));
                    Log.debug(clientId, "order " + m.get(Tags.CL_ORD_ID) + " cancelled");
                } else {
                    rejects.incrementAndGet();
                    Log.debug(clientId, "order " + m.get(Tags.CL_ORD_ID) + " rejected: " + m.get(Tags.TEXT));
                }
            }
            case MsgType.ORDER_CANCEL_REJECT ->
                    Log.debug(clientId, "cancel rejected: " + m.get(Tags.TEXT));
            default -> {}
        }
    }

    public boolean trade(String symbol, boolean buy, double qty) {
        Quote q = quotes.get(symbol);
        FixConnection c = initiator.connection();
        if (q == null || c == null) return false;
        Instrument inst = instruments.get(symbol);
        FixMessage order = FixMessage.of(MsgType.NEW_ORDER_SINGLE)
                .add(Tags.CL_ORD_ID, clientId + "-" + clOrdSeq.incrementAndGet())
                .add(Tags.SYMBOL, symbol)
                .add(Tags.SIDE, buy ? Tags.SIDE_BUY : Tags.SIDE_SELL)
                .add(Tags.ORDER_QTY, (long) qty)
                .add(Tags.ORD_TYPE, 2)
                .add(Tags.PRICE, inst.format(buy ? q.ask() : q.bid()))
                .add(Tags.TIME_IN_FORCE, 4)
                .add(Tags.TRANSACT_TIME, UtcClock.now());
        boolean ok = c.send(order);
        if (ok) ordersSent.incrementAndGet();
        return ok;
    }

    private boolean sendGtcLimit(String symbol, boolean buy, double qty) {
        Quote q = quotes.get(symbol);
        FixConnection c = initiator.connection();
        if (q == null || c == null) return false;
        Instrument inst = instruments.get(symbol);
        double pips;
        synchronized (random) { pips = 1 + random.nextInt(3); }
        double offset = pips * inst.pipSize();
        double px = buy ? q.ask() - offset : q.bid() + offset;
        FixMessage order = FixMessage.of(MsgType.NEW_ORDER_SINGLE)
                .add(Tags.CL_ORD_ID, clientId + "-" + clOrdSeq.incrementAndGet())
                .add(Tags.SYMBOL, symbol)
                .add(Tags.SIDE, buy ? Tags.SIDE_BUY : Tags.SIDE_SELL)
                .add(Tags.ORDER_QTY, (long) qty)
                .add(Tags.ORD_TYPE, 2)
                .add(Tags.PRICE, inst.format(px))
                .add(Tags.TIME_IN_FORCE, 1)
                .add(Tags.TRANSACT_TIME, UtcClock.now());
        boolean ok = c.send(order);
        if (ok) ordersSent.incrementAndGet();
        return ok;
    }

    private boolean sendStop(String symbol, boolean buy, double qty) {
        Quote q = quotes.get(symbol);
        FixConnection c = initiator.connection();
        if (q == null || c == null) return false;
        Instrument inst = instruments.get(symbol);
        double pips;
        synchronized (random) { pips = 2 + random.nextInt(5); }
        double offset = pips * inst.pipSize();
        double stopPx = buy ? q.ask() + offset : q.bid() - offset;
        FixMessage order = FixMessage.of(MsgType.NEW_ORDER_SINGLE)
                .add(Tags.CL_ORD_ID, clientId + "-" + clOrdSeq.incrementAndGet())
                .add(Tags.SYMBOL, symbol)
                .add(Tags.SIDE, buy ? Tags.SIDE_BUY : Tags.SIDE_SELL)
                .add(Tags.ORDER_QTY, (long) qty)
                .add(Tags.ORD_TYPE, 3)
                .add(Tags.STOP_PX, inst.format(stopPx))
                .add(Tags.TIME_IN_FORCE, 1)
                .add(Tags.TRANSACT_TIME, UtcClock.now());
        boolean ok = c.send(order);
        if (ok) ordersSent.incrementAndGet();
        return ok;
    }

    private void maybeCancelWorking() {
        if (workingClOrdIds.isEmpty()) return;
        FixConnection c = initiator.connection();
        if (c == null) return;
        String toCancel = workingClOrdIds.iterator().next();
        FixMessage cancel = FixMessage.of(MsgType.ORDER_CANCEL_REQUEST)
                .add(Tags.ORIG_CL_ORD_ID, toCancel)
                .add(Tags.CL_ORD_ID, clientId + "-CXL-" + clOrdSeq.incrementAndGet())
                .add(Tags.TRANSACT_TIME, UtcClock.now());
        c.send(cancel);
    }

    private void maybeTrade() {
        try {
            if (!initiator.isLoggedOn() || quotes.isEmpty()) return;
            List<String> symbols = List.copyOf(quotes.keySet());
            String symbol;
            boolean buy;
            double qty;
            double dice;
            synchronized (random) {
                symbol = symbols.get(random.nextInt(symbols.size()));
                buy = random.nextBoolean();
                qty = sizes[random.nextInt(sizes.length)];
                dice = random.nextDouble();
            }
            if (dice < 0.05) {
                sendStop(symbol, buy, qty);
            } else if (dice < 0.20) {
                sendGtcLimit(symbol, buy, qty);
            } else if (dice < 0.25 && !workingClOrdIds.isEmpty()) {
                maybeCancelWorking();
            } else {
                trade(symbol, buy, qty);
            }
        } catch (RuntimeException e) {
            Log.warn(clientId, "trade failed: " + e);
        }
    }

    @Override public void close() {
        trader.shutdownNow();
        initiator.close();
    }

    /** Run standalone: java ... SimulatedClient CLIENT_A [host] [port] */
    public static void main(String[] args) throws Exception {
        String id = args.length > 0 ? args[0] : "CLIENT_A";
        String host = args.length > 1 ? args[1] : "localhost";
        int port = args.length > 2 ? Integer.parseInt(args[2]) : 9876;
        new SimulatedClient(id, host, port, Instrument.DEFAULTS, 500,
                new double[] {1_000_000, 2_000_000, 3_000_000}, System.nanoTime()).start();
        Thread.currentThread().join();
    }
}
