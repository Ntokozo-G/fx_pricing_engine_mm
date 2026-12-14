package com.fixprice.fix;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * One live TCP connection carrying one FIX session.
 *
 * <p>All session state changes and socket writes happen under one lock, so sequence numbers go out
 * in order whichever thread sends. Application callbacks run outside the lock, so an application
 * can send on another connection from a callback without deadlocking.
 */
public final class FixConnection {
    private static final ScheduledExecutorService TIMER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "fix-timer");
        t.setDaemon(true);
        return t;
    });

    private final Session session;
    private final Socket socket;
    private final OutputStream out;
    private final FixApplication app;
    private final Object lock = new Object();
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile boolean loggedOnNotified;
    private ScheduledFuture<?> timer;
    private final Runnable onClosed;

    FixConnection(Session session, Socket socket, FixApplication app, Runnable onClosed) throws IOException {
        this.session = session;
        this.socket = socket;
        this.out = socket.getOutputStream();
        this.app = app;
        this.onClosed = onClosed;
        socket.setTcpNoDelay(true);
    }

    public SessionConfig config() { return session.config(); }

    /** The counterparty's CompID. */
    public String counterparty() { return session.config().targetCompId(); }

    public boolean isLoggedOn() { return !closed.get() && session.isLoggedOn(); }

    /** Send an application message. Returns false if not logged on or the write failed. */
    public boolean send(FixMessage body) {
        if (closed.get()) return false;
        synchronized (lock) {
            Session.Send s = session.send(body, System.nanoTime());
            if (s == null) return false;
            return write(s);
        }
    }

    public void logout(String text) {
        List<Session.Action> actions;
        synchronized (lock) {
            actions = session.logout(text, System.nanoTime());
            writeSends(actions);
        }
        afterLock(actions);
    }

    /** Run the read loop on the calling thread until the connection closes. */
    void run(Framer framer, List<Session.Action> initialActions) {
        timer = TIMER.scheduleAtFixedRate(this::tick, 250, 250, TimeUnit.MILLISECONDS);
        afterLock(initialActions);
        try (InputStream in = socket.getInputStream()) {
            drain(framer);
            byte[] buf = new byte[16 * 1024];
            while (!closed.get()) {
                int n = in.read(buf);
                if (n < 0) {
                    close("connection closed by counterparty");
                    break;
                }
                framer.append(buf, 0, n);
                drain(framer);
            }
        } catch (IOException e) {
            close("I/O error: " + e.getMessage());
        }
    }

    /** Process a message that was read before this connection object existed (the acceptor's Logon). */
    List<Session.Action> processFirst(FixMessage logon) {
        synchronized (lock) {
            long now = System.nanoTime();
            List<Session.Action> actions = new java.util.ArrayList<>(session.connected(now));
            actions.addAll(session.onMessage(logon, now));
            writeSends(actions);
            return actions;
        }
    }

    /** Initiator start: send our Logon. */
    List<Session.Action> startInitiator() {
        synchronized (lock) {
            List<Session.Action> actions = session.connected(System.nanoTime());
            writeSends(actions);
            return actions;
        }
    }

    private void drain(Framer framer) {
        byte[] frame;
        while ((frame = framer.nextFrame()) != null) {
            FixMessage m;
            try {
                m = FixMessage.decode(frame);
            } catch (FixDecodeException e) {
                // Garbled messages are ignored, as the FIX spec requires; the gap is recovered by resend.
                Log.warn(name(), "ignoring garbled message: " + e.getMessage());
                continue;
            }
            if (Log.debugEnabled()) Log.debug(name(), "IN  " + m.toPipeString());
            FixMessageLog.record(name(), "IN", m);
            List<Session.Action> actions;
            synchronized (lock) {
                actions = session.onMessage(m, System.nanoTime());
                writeSends(actions);
            }
            afterLock(actions);
            if (closed.get()) return;
        }
    }

    private void tick() {
        if (closed.get()) return;
        List<Session.Action> actions;
        synchronized (lock) {
            actions = session.onTimer(System.nanoTime());
            writeSends(actions);
        }
        afterLock(actions);
    }

    private void writeSends(List<Session.Action> actions) {
        for (Session.Action a : actions) {
            if (a instanceof Session.Send s && !write(s)) return;
        }
    }

    private boolean write(Session.Send s) {
        try {
            out.write(s.bytes());
            out.flush();
            if (Log.debugEnabled()) Log.debug(name(), "OUT " + s.message().toPipeString());
            FixMessageLog.record(name(), "OUT", s.message());
            return true;
        } catch (IOException e) {
            Thread.ofVirtual().start(() -> close("write failed: " + e.getMessage()));
            return false;
        }
    }

    private void afterLock(List<Session.Action> actions) {
        for (Session.Action a : actions) {
            switch (a) {
                case Session.Deliver d -> safely(() -> app.onMessage(this, d.message()));
                case Session.LoggedOn l -> {
                    loggedOnNotified = true;
                    Log.info(name(), "logged on");
                    safely(() -> app.onLogon(this));
                }
                case Session.Disconnect d -> close(d.reason());
                case Session.Send s -> {}
            }
        }
    }

    /** Close the socket. Safe to call more than once. */
    public void close(String reason) {
        if (!closed.compareAndSet(false, true)) return;
        if (timer != null) timer.cancel(false);
        synchronized (lock) {
            session.disconnected();
        }
        try { socket.close(); } catch (IOException ignored) {}
        Log.info(name(), "disconnected: " + reason);
        if (loggedOnNotified) safely(() -> app.onLogout(this, reason));
        if (onClosed != null) onClosed.run();
    }

    private void safely(Runnable r) {
        try {
            r.run();
        } catch (RuntimeException e) {
            Log.warn(name(), "application callback failed: " + e);
        }
    }

    private String name() { return "fix " + session.config(); }
}
