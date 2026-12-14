package com.fixprice.fix;

import com.fixprice.fix.Tags.MsgType;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The FIX session protocol as a pure state machine: no sockets, no threads, no clock.
 *
 * <p>The transport feeds it events (connected, message, timer tick) with the current time in
 * nanoseconds, and it answers with {@link Action}s: bytes to send, messages to deliver to the
 * application, a logon notice, or a disconnect. That makes every protocol rule testable without a
 * network.
 *
 * <p>Sequence numbers survive reconnects: the same Session object is reused for the next
 * connection, which is how a dropped client resumes where it left off.
 *
 * <p>Not thread-safe; {@link FixConnection} serialises access.
 */
public final class Session {

    public enum State { DISCONNECTED, LOGON_SENT, AWAITING_LOGON, ACTIVE, LOGOUT_SENT }

    public sealed interface Action permits Send, Deliver, LoggedOn, Disconnect {}
    public record Send(byte[] bytes, FixMessage message) implements Action {}
    public record Deliver(FixMessage message) implements Action {}
    public record LoggedOn() implements Action {}
    public record Disconnect(String reason) implements Action {}

    private static final long NANOS_PER_SEC = 1_000_000_000L;
    private static final long LOGON_TIMEOUT = 10 * NANOS_PER_SEC;
    private static final long LOGOUT_TIMEOUT = 5 * NANOS_PER_SEC;

    private record Stored(FixMessage body, String sendingTime) {}

    private final SessionConfig cfg;
    private State state = State.DISCONNECTED;
    private long nextOut = 1;
    private long nextIn = 1;
    /** Application messages we sent, by sequence number, for answering ResendRequests. */
    private final TreeMap<Long, Stored> sent = new TreeMap<>();
    private final int maxStored;

    private long heartbeatNanos;
    private long lastSent;
    private long lastReceived;
    private long testRequestSentAt = -1;
    private int testRequestCounter;
    private long resendTarget; // 0 = no resend outstanding
    private long logoutSentAt;

    public Session(SessionConfig cfg) {
        this(cfg, 100_000);
    }

    public Session(SessionConfig cfg, int maxStored) {
        this.cfg = cfg;
        this.maxStored = maxStored;
        this.heartbeatNanos = cfg.heartbeatSecs() * NANOS_PER_SEC;
    }

    public SessionConfig config() { return cfg; }
    public State state() { return state; }
    public long nextOutgoingSeq() { return nextOut; }
    public long nextIncomingSeq() { return nextIn; }
    public boolean isLoggedOn() { return state == State.ACTIVE; }

    /** For tests and operations: force sequence numbers (like QuickFIX's "set next seq"). */
    public void setSequenceNumbers(long nextOutgoing, long nextIncoming) {
        this.nextOut = nextOutgoing;
        this.nextIn = nextIncoming;
    }

    // ---------------------------------------------------------------- events

    /** The transport connected. An initiator sends Logon; an acceptor waits for one. */
    public List<Action> connected(long now) {
        List<Action> out = new ArrayList<>();
        lastSent = lastReceived = now;
        testRequestSentAt = -1;
        resendTarget = 0;
        if (cfg.role() == SessionConfig.Role.INITIATOR) {
            heartbeatNanos = cfg.heartbeatSecs() * NANOS_PER_SEC;
            if (cfg.resetOnLogon()) resetSequences();
            FixMessage logon = FixMessage.of(MsgType.LOGON)
                    .add(Tags.ENCRYPT_METHOD, 0)
                    .add(Tags.HEART_BT_INT, cfg.heartbeatSecs());
            if (cfg.resetOnLogon()) logon.add(Tags.RESET_SEQ_NUM_FLAG, "Y");
            out.add(sendAdmin(logon, now));
            state = State.LOGON_SENT;
        } else {
            state = State.AWAITING_LOGON;
        }
        return out;
    }

    public void disconnected() {
        state = State.DISCONNECTED;
        testRequestSentAt = -1;
        resendTarget = 0;
    }

    public List<Action> onMessage(FixMessage m, long now) {
        List<Action> out = new ArrayList<>();
        if (state == State.DISCONNECTED) return out;
        lastReceived = now;
        testRequestSentAt = -1;

        if (!cfg.beginString().equals(m.beginString())
                || !cfg.targetCompId().equals(m.get(Tags.SENDER_COMP_ID))
                || !cfg.senderCompId().equals(m.get(Tags.TARGET_COMP_ID))) {
            return logoutAndDisconnect("BeginString or CompID mismatch", now, out);
        }
        long seq = m.getLong(Tags.MSG_SEQ_NUM, -1);
        if (seq <= 0) return logoutAndDisconnect("missing MsgSeqNum", now, out);
        String type = m.msgType();

        switch (state) {
            case AWAITING_LOGON -> {
                if (!MsgType.LOGON.equals(type)) {
                    out.add(new Disconnect("first message was not Logon"));
                    return out;
                }
                boolean reset = m.getFlag(Tags.RESET_SEQ_NUM_FLAG);
                if (reset) resetSequences();
                if (seq < nextIn) {
                    return logoutAndDisconnect("MsgSeqNum too low, expected " + nextIn + " got " + seq, now, out);
                }
                long hb = m.getLong(Tags.HEART_BT_INT, cfg.heartbeatSecs());
                heartbeatNanos = Math.max(1, hb) * NANOS_PER_SEC;
                FixMessage reply = FixMessage.of(MsgType.LOGON)
                        .add(Tags.ENCRYPT_METHOD, 0)
                        .add(Tags.HEART_BT_INT, hb);
                if (reset) reply.add(Tags.RESET_SEQ_NUM_FLAG, "Y");
                out.add(sendAdmin(reply, now));
                state = State.ACTIVE;
                out.add(new LoggedOn());
                processSequenced(m, seq, now, out);
            }
            case LOGON_SENT -> {
                if (!MsgType.LOGON.equals(type)) {
                    if (MsgType.LOGOUT.equals(type)) {
                        out.add(new Disconnect("logon refused: " + m.get(Tags.TEXT)));
                    } else {
                        out.add(new Disconnect("expected Logon response, got " + type));
                    }
                    return out;
                }
                if (seq < nextIn && !cfg.resetOnLogon()) {
                    return logoutAndDisconnect("MsgSeqNum too low, expected " + nextIn + " got " + seq, now, out);
                }
                state = State.ACTIVE;
                out.add(new LoggedOn());
                processSequenced(m, seq, now, out);
            }
            case ACTIVE, LOGOUT_SENT -> processSequenced(m, seq, now, out);
            default -> {}
        }
        return out;
    }

    /** Call regularly (every few hundred ms): heartbeats, test requests and timeouts. */
    public List<Action> onTimer(long now) {
        List<Action> out = new ArrayList<>();
        switch (state) {
            case LOGON_SENT, AWAITING_LOGON -> {
                if (now - lastReceived > LOGON_TIMEOUT) out.add(new Disconnect("logon timeout"));
            }
            case LOGOUT_SENT -> {
                if (now - logoutSentAt > LOGOUT_TIMEOUT) out.add(new Disconnect("logout timeout"));
            }
            case ACTIVE -> {
                if (testRequestSentAt >= 0 && now - testRequestSentAt > heartbeatNanos) {
                    out.add(new Disconnect("no response to TestRequest"));
                    return out;
                }
                if (testRequestSentAt < 0 && now - lastReceived > heartbeatNanos + heartbeatNanos / 5) {
                    out.add(sendAdmin(FixMessage.of(MsgType.TEST_REQUEST)
                            .add(Tags.TEST_REQ_ID, "TEST" + (++testRequestCounter)), now));
                    testRequestSentAt = now;
                }
                if (now - lastSent >= heartbeatNanos) {
                    out.add(sendAdmin(FixMessage.of(MsgType.HEARTBEAT), now));
                }
            }
            default -> {}
        }
        return out;
    }

    /**
     * Stamp and send an application message. Returns null if the session is not logged on.
     * The message is stored so it can be resent if the counterparty asks.
     */
    public Send send(FixMessage body, long now) {
        if (state != State.ACTIVE) return null;
        long seq = nextOut++;
        String time = UtcClock.now();
        FixMessage stamped = stamp(body, seq, time, null);
        if (!MsgType.isAdmin(body.msgType())) {
            sent.put(seq, new Stored(body, time));
            while (sent.size() > maxStored) sent.pollFirstEntry();
        }
        lastSent = now;
        return new Send(stamped.encode(), stamped);
    }

    /** Start a graceful logout. */
    public List<Action> logout(String text, long now) {
        List<Action> out = new ArrayList<>();
        if (state != State.ACTIVE) return out;
        FixMessage lo = FixMessage.of(MsgType.LOGOUT);
        if (text != null) lo.add(Tags.TEXT, text);
        out.add(sendAdmin(lo, now));
        state = State.LOGOUT_SENT;
        logoutSentAt = now;
        return out;
    }

    // ---------------------------------------------------------------- internals

    private void processSequenced(FixMessage m, long seq, long now, List<Action> out) {
        String type = m.msgType();

        // SequenceReset in Reset mode ignores MsgSeqNum entirely.
        if (MsgType.SEQUENCE_RESET.equals(type) && !m.getFlag(Tags.GAP_FILL_FLAG)) {
            long newSeq = m.getLong(Tags.NEW_SEQ_NO, -1);
            if (newSeq > nextIn) nextIn = newSeq;
            return;
        }

        if (seq > nextIn) {
            // Gap: ask for everything from what we expected, once per gap.
            if (resendTarget == 0 || seq > resendTarget) {
                out.add(sendAdmin(FixMessage.of(MsgType.RESEND_REQUEST)
                        .add(Tags.BEGIN_SEQ_NO, nextIn)
                        .add(Tags.END_SEQ_NO, 0), now));
                resendTarget = seq;
            }
            if (MsgType.LOGOUT.equals(type)) handleLogout(now, out);
            return;
        }
        if (seq < nextIn) {
            if (m.getFlag(Tags.POSS_DUP_FLAG)) return; // a duplicate we already processed
            logoutAndDisconnect("MsgSeqNum too low, expected " + nextIn + " got " + seq, now, out);
            return;
        }

        // seq == nextIn
        if (MsgType.SEQUENCE_RESET.equals(type)) {
            long newSeq = m.getLong(Tags.NEW_SEQ_NO, -1);
            nextIn = Math.max(nextIn + 1, newSeq);
        } else {
            nextIn++;
        }
        if (resendTarget != 0 && nextIn > resendTarget) resendTarget = 0;

        switch (type) {
            case MsgType.LOGON, MsgType.HEARTBEAT, MsgType.SEQUENCE_RESET -> {}
            case MsgType.TEST_REQUEST -> out.add(sendAdmin(FixMessage.of(MsgType.HEARTBEAT)
                    .add(Tags.TEST_REQ_ID, m.get(Tags.TEST_REQ_ID)), now));
            case MsgType.RESEND_REQUEST -> resend(m.getLong(Tags.BEGIN_SEQ_NO, 1), m.getLong(Tags.END_SEQ_NO, 0), now, out);
            case MsgType.LOGOUT -> handleLogout(now, out);
            default -> out.add(new Deliver(m)); // Reject and all application messages
        }
    }

    private void handleLogout(long now, List<Action> out) {
        if (state == State.LOGOUT_SENT) {
            out.add(new Disconnect("logout complete"));
        } else {
            out.add(sendAdmin(FixMessage.of(MsgType.LOGOUT), now));
            out.add(new Disconnect("counterparty logged out"));
        }
    }

    /** Answer a ResendRequest: replay stored application messages, gap-fill everything else. */
    private void resend(long begin, long end, long now, List<Action> out) {
        long last = (end == 0 || end >= nextOut) ? nextOut - 1 : end;
        long gapStart = -1;
        for (long s = Math.max(1, begin); s <= last; s++) {
            Stored st = sent.get(s);
            if (st == null) {
                if (gapStart < 0) gapStart = s;
                continue;
            }
            if (gapStart > 0) {
                out.add(gapFill(gapStart, s, now));
                gapStart = -1;
            }
            FixMessage again = stamp(st.body(), s, UtcClock.now(), st.sendingTime());
            out.add(new Send(again.encode(), again));
        }
        if (gapStart > 0) out.add(gapFill(gapStart, last + 1, now));
        lastSent = now;
    }

    private Send gapFill(long seq, long newSeq, long now) {
        FixMessage gf = FixMessage.of(MsgType.SEQUENCE_RESET)
                .add(Tags.GAP_FILL_FLAG, "Y")
                .add(Tags.NEW_SEQ_NO, newSeq);
        FixMessage stamped = stamp(gf, seq, UtcClock.now(), UtcClock.now());
        lastSent = now;
        return new Send(stamped.encode(), stamped);
    }

    private Send sendAdmin(FixMessage body, long now) {
        long seq = nextOut++;
        FixMessage stamped = stamp(body, seq, UtcClock.now(), null);
        lastSent = now;
        return new Send(stamped.encode(), stamped);
    }

    private List<Action> logoutAndDisconnect(String reason, long now, List<Action> out) {
        out.add(sendAdmin(FixMessage.of(MsgType.LOGOUT).add(Tags.TEXT, reason), now));
        out.add(new Disconnect(reason));
        return out;
    }

    /** Header first (49, 56, 34, 52 and PossDup fields), then the body fields in order. */
    private FixMessage stamp(FixMessage body, long seq, String sendingTime, String origSendingTime) {
        FixMessage m = new FixMessage(cfg.beginString(), body.msgType())
                .add(Tags.SENDER_COMP_ID, cfg.senderCompId())
                .add(Tags.TARGET_COMP_ID, cfg.targetCompId())
                .add(Tags.MSG_SEQ_NUM, seq)
                .add(Tags.SENDING_TIME, sendingTime);
        if (origSendingTime != null) {
            m.add(Tags.POSS_DUP_FLAG, "Y").add(Tags.ORIG_SENDING_TIME, origSendingTime);
        }
        for (FixMessage.Field f : body.fields()) m.add(f.tag(), f.value());
        return m;
    }

    private void resetSequences() {
        nextOut = 1;
        nextIn = 1;
        sent.clear();
    }

    /** Snapshot of stored messages, for tests. */
    Map<Long, ?> storedForTest() { return sent; }
}
