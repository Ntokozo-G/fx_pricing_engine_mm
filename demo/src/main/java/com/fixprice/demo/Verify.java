package com.fixprice.demo;

import com.fixprice.client.SimulatedClient;
import com.fixprice.common.Instrument;
import com.fixprice.engine.PricingEngine;
import com.fixprice.engine.RiskLimits;
import com.fixprice.engine.Trade;
import com.fixprice.engine.pricing.ClientQuote;
import com.fixprice.engine.pricing.ClientTier;
import com.fixprice.engine.pricing.InventorySkewPricer;
import com.fixprice.engine.pricing.PricingContext;
import com.fixprice.engine.pricing.TieredMarkupPricer;
import com.fixprice.fix.FixAcceptor;
import com.fixprice.fix.FixApplication;
import com.fixprice.fix.FixConnection;
import com.fixprice.fix.FixDecodeException;
import com.fixprice.fix.FixInitiator;
import com.fixprice.fix.FixMessage;
import com.fixprice.fix.Framer;
import com.fixprice.fix.Log;
import com.fixprice.fix.Session;
import com.fixprice.fix.SessionConfig;
import com.fixprice.fix.Tags;
import com.fixprice.fix.Tags.MsgType;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Checks for the platform, runnable with no test library: ./gradlew :demo:verify
 * Unit checks for the FIX codec, framer, session protocol, pricers and positions, then a reconnect
 * test over real sockets and a full lifecycle run with consistency checks.
 */
public final class Verify {
    private static int passed, failed;

    public static void main(String[] args) throws Exception {
        Log.setLevel(Log.Level.WARN);
        codec();
        framer();
        sessionProtocol();
        pricers();
        positions();
        reconnect();
        lifecycle();
        System.out.printf("%n%d checks passed, %d failed%n", passed, failed);
        System.exit(failed == 0 ? 0 : 1);
    }

    // ------------------------------------------------------------ codec and framer

    static void codec() throws Exception {
        section("FIX codec");
        FixMessage logon = new FixMessage("FIX.4.4", MsgType.LOGON)
                .add(Tags.SENDER_COMP_ID, "ENGINE").add(Tags.TARGET_COMP_ID, "CLIENT_A")
                .add(Tags.MSG_SEQ_NUM, 1).add(Tags.SENDING_TIME, "20261208-07:45:00.000")
                .add(Tags.ENCRYPT_METHOD, 0).add(Tags.HEART_BT_INT, 30);
        String wire = logon.toPipeString();
        String body = "35=A|49=ENGINE|56=CLIENT_A|34=1|52=20261208-07:45:00.000|98=0|108=30|";
        check(wire.startsWith("8=FIX.4.4|9=" + body.length() + "|" + body), "encodes header and BodyLength");

        // Checksum computed independently of the encoder
        byte[] head = (("8=FIX.4.4|9=" + body.length() + "|" + body).replace('|', '\u0001')).getBytes(StandardCharsets.US_ASCII);
        int sum = 0;
        for (byte b : head) sum += b & 0xFF;
        check(wire.endsWith(String.format("10=%03d|", sum % 256)), "CheckSum matches independent calculation");

        FixMessage back = FixMessage.decode(logon.encode());
        check(back.msgType().equals("A") && "30".equals(back.get(Tags.HEART_BT_INT))
                && back.fields().equals(logon.fields()), "round trip keeps every field");

        byte[] bad = logon.encode();
        bad[bad.length - 2] = (byte) (bad[bad.length - 2] == '0' ? '1' : '0');
        check(throwsDecode(bad, "CheckSum"), "rejects wrong CheckSum");
        check(throwsDecode(pipes("8=FIX.4.4|9=99|35=0|10=000|"), "BodyLength"), "rejects wrong BodyLength");
        check(throwsDecode(pipes("9=5|8=FIX.4.4|35=0|10=000|"), "expected tag 8"), "rejects bad header order");
        check(throwsDecode(pipes("8=FIX.4.4|9=5|35=0|junk|10=000|"), "malformed"), "rejects malformed field");

        FixMessage snap = FixMessage.of(MsgType.MARKET_DATA_SNAPSHOT).add(Tags.SYMBOL, "USD/ZAR")
                .add(Tags.NO_MD_ENTRIES, 2).add(Tags.MD_ENTRY_TYPE, 0).add(Tags.MD_ENTRY_PX, "18.10")
                .add(Tags.MD_ENTRY_TYPE, 1).add(Tags.MD_ENTRY_PX, "18.11");
        FixMessage snapBack = FixMessage.decode(copyWithBegin(snap).encode());
        List<String> pxs = snapBack.fields().stream().filter(f -> f.tag() == Tags.MD_ENTRY_PX).map(FixMessage.Field::value).toList();
        check(pxs.equals(List.of("18.10", "18.11")), "repeating group order kept");
    }

    static void framer() {
        section("Framer");
        List<byte[]> msgs = new ArrayList<>();
        for (int i = 1; i <= 3; i++) {
            msgs.add(new FixMessage("FIX.4.4", MsgType.HEARTBEAT).add(Tags.MSG_SEQ_NUM, i).encode());
        }
        byte[] stream = concat(msgs);
        Framer f = new Framer(4096);
        List<String> seqs = new ArrayList<>();
        for (byte b : stream) {
            f.append(new byte[] {b}, 0, 1);
            byte[] fr;
            while ((fr = f.nextFrame()) != null) seqs.add(decodeQuiet(fr).get(Tags.MSG_SEQ_NUM));
        }
        check(seqs.equals(List.of("1", "2", "3")) && f.buffered() == 0, "splits messages fed one byte at a time");

        Framer g = new Framer(4096);
        byte[] noise = "noise\u0001junk\u0001".getBytes(StandardCharsets.US_ASCII);
        g.append(noise, 0, noise.length);
        g.append(msgs.get(1), 0, msgs.get(1).length);
        byte[] fr = g.nextFrame();
        check(fr != null && "2".equals(decodeQuiet(fr).get(Tags.MSG_SEQ_NUM)), "skips garbage and resyncs");

        Framer h = new Framer(256);
        byte[] huge = pipes("8=FIX.4.4|9=999999|35=0|");
        h.append(huge, 0, huge.length);
        h.append(msgs.get(2), 0, msgs.get(2).length);
        fr = h.nextFrame();
        check(fr != null && "3".equals(decodeQuiet(fr).get(Tags.MSG_SEQ_NUM)), "drops oversized BodyLength");
    }

    // ------------------------------------------------------------ session protocol, no network

    static void sessionProtocol() throws Exception {
        section("Session protocol");
        long s = 1_000_000_000L;
        long t = 0;
        Session client = new Session(SessionConfig.initiator("CLIENT_A", "ENGINE", 30));
        Session engine = new Session(SessionConfig.acceptor("ENGINE", "CLIENT_A"));

        List<FixMessage> c1 = sends(client.connected(t));
        engine.connected(t);
        List<Session.Action> e1 = engine.onMessage(c1.get(0), t);
        check(has(e1, Session.LoggedOn.class) && engine.isLoggedOn(), "acceptor accepts Logon");
        List<Session.Action> c2 = client.onMessage(sends(e1).get(0), t);
        check(has(c2, Session.LoggedOn.class) && client.isLoggedOn(), "initiator sees Logon reply");

        FixMessage order = FixMessage.of(MsgType.NEW_ORDER_SINGLE).add(Tags.CL_ORD_ID, "O1").add(Tags.SYMBOL, "EUR/USD");
        Session.Send sent = client.send(order, t);
        List<Session.Action> e2 = engine.onMessage(FixMessage.decode(sent.bytes()), t);
        check(e2.size() == 1 && e2.get(0) instanceof Session.Deliver d && "O1".equals(d.message().get(Tags.CL_ORD_ID)),
                "application message delivered");

        List<FixMessage> hb = sends(client.onTimer(t + 31 * s));
        check(hb.stream().anyMatch(m -> m.msgType().equals(MsgType.HEARTBEAT)), "heartbeat after idle interval");
        List<FixMessage> tr = sends(engine.onTimer(t + 37 * s));
        check(tr.stream().anyMatch(m -> m.msgType().equals(MsgType.TEST_REQUEST)), "TestRequest when counterparty goes quiet");
        List<FixMessage> trReply = sends(client.onMessage(tr.stream().filter(m -> m.msgType().equals(MsgType.TEST_REQUEST)).findFirst().get(), t + 37 * s));
        check(trReply.size() == 1 && trReply.get(0).msgType().equals(MsgType.HEARTBEAT)
                && trReply.get(0).get(Tags.TEST_REQ_ID) != null, "TestRequest answered with Heartbeat carrying its ID");
        List<Session.Action> dead = engine.onTimer(t + 37 * s + 31 * s);
        check(has(dead, Session.Disconnect.class), "disconnect when TestRequest goes unanswered");

        // Fresh pair for gap recovery
        client = new Session(SessionConfig.initiator("CLIENT_A", "ENGINE", 30));
        engine = new Session(SessionConfig.acceptor("ENGINE", "CLIENT_A"));
        engine.connected(t);
        client.onMessage(sends(engine.onMessage(sends(client.connected(t)).get(0), t)).get(0), t);
        Session.Send a1 = client.send(FixMessage.of(MsgType.NEW_ORDER_SINGLE).add(Tags.CL_ORD_ID, "A1"), t); // seq 2, lost
        Session.Send a2 = client.send(FixMessage.of(MsgType.NEW_ORDER_SINGLE).add(Tags.CL_ORD_ID, "A2"), t); // seq 3
        List<Session.Action> gap = engine.onMessage(FixMessage.decode(a2.bytes()), t);
        List<FixMessage> rr = sends(gap);
        check(rr.size() == 1 && rr.get(0).msgType().equals(MsgType.RESEND_REQUEST) && "2".equals(rr.get(0).get(Tags.BEGIN_SEQ_NO))
                && !has(gap, Session.Deliver.class), "gap detected: ResendRequest from 2, message held back");
        List<FixMessage> replay = sends(client.onMessage(rr.get(0), t));
        check(replay.size() == 2 && replay.stream().allMatch(m -> m.getFlag(Tags.POSS_DUP_FLAG)),
                "resend replays both orders with PossDup");
        List<String> delivered = new ArrayList<>();
        for (FixMessage m : replay) {
            for (Session.Action a : engine.onMessage(m, t)) if (a instanceof Session.Deliver d) delivered.add(d.message().get(Tags.CL_ORD_ID));
        }
        check(delivered.equals(List.of("A1", "A2")), "recovered messages delivered in order");
        check(a1 != null && engine.nextIncomingSeq() == client.nextOutgoingSeq(), "sequence back in sync after recovery");

        // Admin messages (the Logon at seq 1) are gap-filled, not replayed
        List<FixMessage> rr2 = List.of(new FixMessage("FIX.4.4", MsgType.RESEND_REQUEST)
                .add(Tags.SENDER_COMP_ID, "ENGINE").add(Tags.TARGET_COMP_ID, "CLIENT_A")
                .add(Tags.MSG_SEQ_NUM, engine.nextOutgoingSeq()).add(Tags.SENDING_TIME, "x")
                .add(Tags.BEGIN_SEQ_NO, 1).add(Tags.END_SEQ_NO, 0));
        engine.setSequenceNumbers(engine.nextOutgoingSeq() + 1, engine.nextIncomingSeq());
        List<FixMessage> full = sends(client.onMessage(rr2.get(0), t + 31 * s));
        check(!full.isEmpty() && full.get(0).msgType().equals(MsgType.SEQUENCE_RESET) && full.get(0).getFlag(Tags.GAP_FILL_FLAG)
                && "1".equals(full.get(0).get(Tags.MSG_SEQ_NUM)) && "2".equals(full.get(0).get(Tags.NEW_SEQ_NO)),
                "Logon gap-filled on resend, orders replayed");

        // Sequence number too low is fatal
        FixMessage old = new FixMessage("FIX.4.4", MsgType.HEARTBEAT).add(Tags.SENDER_COMP_ID, "CLIENT_A")
                .add(Tags.TARGET_COMP_ID, "ENGINE").add(Tags.MSG_SEQ_NUM, 1).add(Tags.SENDING_TIME, "x");
        List<Session.Action> low = engine.onMessage(old, t);
        check(has(low, Session.Disconnect.class) && sends(low).get(0).msgType().equals(MsgType.LOGOUT),
                "MsgSeqNum too low: Logout and disconnect");

        // Wrong CompID is refused
        Session e3 = new Session(SessionConfig.acceptor("ENGINE", "CLIENT_A"));
        e3.connected(t);
        FixMessage spoof = new FixMessage("FIX.4.4", MsgType.LOGON).add(Tags.SENDER_COMP_ID, "SOMEONE")
                .add(Tags.TARGET_COMP_ID, "ENGINE").add(Tags.MSG_SEQ_NUM, 1).add(Tags.SENDING_TIME, "x");
        check(has(e3.onMessage(spoof, t), Session.Disconnect.class) && !e3.isLoggedOn(), "wrong CompID refused");
    }

    // ------------------------------------------------------------ pricing and positions

    static void pricers() {
        section("Pricers");
        Instrument eur = Instrument.DEFAULTS.get("EUR/USD");
        RiskLimits lim = RiskLimits.defaults();
        PricingContext flat = new PricingContext(eur, "C", ClientTier.GOLD, 1.08500, 1.08510, 3, 0, lim);
        ClientQuote q = new TieredMarkupPricer().price(flat);
        check(near(q.bid(), 1.08495) && near(q.ask(), 1.08515), "GOLD adds 0.5 pip each side");

        InventorySkewPricer skew = new InventorySkewPricer(new TieredMarkupPricer());
        check(near(skew.price(flat).mid(), q.mid()), "no skew when flat");
        PricingContext longHalf = new PricingContext(eur, "C", ClientTier.GOLD, 1.08500, 1.08510, 3, 10_000_000, lim);
        ClientQuote ql = skew.price(longHalf);
        check(near(ql.mid(), q.mid() - 0.75 * eur.pipSize()), "long half the limit: prices move down 0.75 pip");
        check(near(ql.ask() - ql.bid(), q.ask() - q.bid()), "skew keeps the spread width");
        PricingContext shortFull = new PricingContext(eur, "C", ClientTier.GOLD, 1.08500, 1.08510, 3, -40_000_000, lim);
        check(near(skew.price(shortFull).mid(), q.mid() + 1.5 * eur.pipSize()), "skew capped at max when past the limit");
    }

    static void positions() {
        section("Positions and P&L");
        com.fixprice.engine.Positions p = new com.fixprice.engine.Positions(Map.of("EUR/USD", Instrument.DEFAULTS.get("EUR/USD")));
        p.apply("EUR/USD", 1_000_000, 1.10);
        p.apply("EUR/USD", -1_000_000, 1.12);
        check(p.qty("EUR/USD") == 0 && near(p.get("EUR/USD").realizedQuote(), 20_000), "buy then sell: realized 20,000 USD");
        p.apply("EUR/USD", 2_000_000, 1.00);
        p.apply("EUR/USD", 1_000_000, 1.03);
        check(near(p.get("EUR/USD").avgPx(), 1.01), "average price of adds");
        p.apply("EUR/USD", -4_000_000, 1.05);
        check(p.qty("EUR/USD") == -1_000_000 && near(p.get("EUR/USD").avgPx(), 1.05)
                && near(p.get("EUR/USD").realizedQuote(), 20_000 + 3_000_000 * 0.04), "flip: realizes closed part, new avg at fill");
        check(near(p.get("EUR/USD").unrealizedQuote(1.04), 10_000), "unrealized on the short");
    }

    // ------------------------------------------------------------ over the network

    static void reconnect() throws Exception {
        section("Reconnect recovery (sockets)");
        List<String> received = new CopyOnWriteArrayList<>();
        FixApplication sink = (conn, m) -> received.add(m.get(Tags.CL_ORD_ID));
        try (FixAcceptor acc = new FixAcceptor(0, List.of(SessionConfig.acceptor("ENGINE", "CLIENT_X")), sink).start();
             FixInitiator ini = new FixInitiator("localhost", acc.localPort(),
                     SessionConfig.initiator("CLIENT_X", "ENGINE", 30), (c, m) -> {}, 200).start()) {
            FullLifecycleDemo.waitFor("logon", ini::isLoggedOn, 5000);
            for (int i = 1; i <= 3; i++) ini.connection().send(FixMessage.of(MsgType.NEW_ORDER_SINGLE).add(Tags.CL_ORD_ID, "R" + i));
            FullLifecycleDemo.waitFor("3 messages", () -> received.size() == 3, 5000);
            long seqBefore = ini.session().nextOutgoingSeq();

            ini.dropConnection();
            Thread.sleep(100);
            FullLifecycleDemo.waitFor("re-logon", ini::isLoggedOn, 5000);
            check(ini.session().nextOutgoingSeq() > seqBefore, "sequence numbers continue after reconnect (no reset)");
            ini.connection().send(FixMessage.of(MsgType.NEW_ORDER_SINGLE).add(Tags.CL_ORD_ID, "R4"));
            FullLifecycleDemo.waitFor("4th message", () -> received.size() == 4, 5000);
            check(received.equals(List.of("R1", "R2", "R3", "R4")), "messages after reconnect delivered, none duplicated");
            check(acc.session("ENGINE", "CLIENT_X").nextIncomingSeq() == ini.session().nextOutgoingSeq(),
                    "both sides agree on sequence numbers");

            // A second connection for the same session is refused
            try (FixInitiator dup = new FixInitiator("localhost", acc.localPort(),
                    SessionConfig.initiator("CLIENT_X", "ENGINE", 30), (c, m) -> {}, 60_000).start()) {
                Thread.sleep(500);
                check(!dup.isLoggedOn() && ini.isLoggedOn(), "duplicate logon refused, original stays up");
            }
        }
    }

    static void lifecycle() throws Exception {
        section("Full trade lifecycle (sockets, 8 seconds)");
        FullLifecycleDemo.Result r = FullLifecycleDemo.run(8, false);
        PricingEngine.Snapshot s = r.engine();
        RiskLimits lim = RiskLimits.defaults();

        check(s.quotesSent() > 100, "prices streamed to clients (" + s.quotesSent() + ")");
        check(s.clientFills() > 20, "client orders filled (" + s.clientFills() + ")");
        check(s.hedgesFilled() > 0, "positions hedged with LPs (" + s.hedgesFilled() + " fills)");
        check(s.hedgesTimedOut() == 0, "no hedge orders lost");
        check(s.positions().values().stream().allMatch(p -> Math.abs(p.qty()) <= lim.maxPosition()),
                "every position within the hard limit");
        check(s.positions().values().stream().allMatch(p -> Math.abs(p.qty()) <= lim.hedgeThreshold() + lim.maxClientOrder()),
                "hedger keeps positions near the threshold");

        Map<String, Double> fromBlotter = new HashMap<>();
        for (Trade t : s.blotter()) fromBlotter.merge(t.symbol(), t.signedQty(), Double::sum);
        check(s.positions().values().stream().allMatch(p -> near(p.qty(), fromBlotter.getOrDefault(p.symbol(), 0.0))),
                "positions equal the sum of blotter trades");

        long clientSideFills = r.clients().stream().mapToLong(c -> c.fills.get()).sum();
        long clientSideRejects = r.clients().stream().mapToLong(c -> c.rejects.get()).sum();
        check(clientSideFills == s.clientFills() && clientSideRejects == s.clientRejects(),
                "clients received an ExecutionReport for every order");

        Map<String, Double> clientNet = new HashMap<>();
        for (SimulatedClient c : r.clients()) c.positions().forEach((sym, q) -> clientNet.merge(sym, q, Double::sum));
        Map<String, Double> ourClientSide = new HashMap<>();
        for (Trade t : s.blotter()) if (t.kind() == Trade.Kind.CLIENT) ourClientSide.merge(t.symbol(), t.signedQty(), Double::sum);
        check(ourClientSide.entrySet().stream().allMatch(e -> near(-e.getValue(), clientNet.getOrDefault(e.getKey(), 0.0))),
                "clients' positions mirror our client trades");
        long lpFills = r.lps().ordersFilled.get();
        check(lpFills == s.hedgesFilled(), "every LP fill booked as a hedge");
        FullLifecycleDemo.printSummary(r);
    }

    // ------------------------------------------------------------ helpers

    private static void section(String name) { System.out.println("\n" + name); }

    private static void check(boolean ok, String what) {
        if (ok) passed++; else failed++;
        System.out.println((ok ? "  PASS  " : "  FAIL  ") + what);
    }

    private static boolean near(double a, double b) { return Math.abs(a - b) < 1e-6 * Math.max(1, Math.abs(b)); }

    private static byte[] pipes(String s) { return s.replace('|', '\u0001').getBytes(StandardCharsets.US_ASCII); }

    private static boolean throwsDecode(byte[] b, String containing) {
        try {
            FixMessage.decode(b);
            return false;
        } catch (FixDecodeException e) {
            return e.getMessage().contains(containing);
        }
    }

    private static FixMessage decodeQuiet(byte[] b) {
        try { return FixMessage.decode(b); } catch (FixDecodeException e) { throw new IllegalStateException(e); }
    }

    private static FixMessage copyWithBegin(FixMessage body) {
        FixMessage m = new FixMessage("FIX.4.4", body.msgType());
        body.fields().forEach(f -> m.add(f.tag(), f.value()));
        return m;
    }

    private static byte[] concat(List<byte[]> parts) {
        int n = parts.stream().mapToInt(p -> p.length).sum();
        byte[] out = new byte[n];
        int pos = 0;
        for (byte[] p : parts) { System.arraycopy(p, 0, out, pos, p.length); pos += p.length; }
        return out;
    }

    private static List<FixMessage> sends(List<Session.Action> actions) throws FixDecodeException {
        List<FixMessage> out = new ArrayList<>();
        for (Session.Action a : actions) if (a instanceof Session.Send s) out.add(FixMessage.decode(s.bytes()));
        return out;
    }

    private static boolean has(List<Session.Action> actions, Class<?> type) {
        return actions.stream().anyMatch(type::isInstance);
    }
}
