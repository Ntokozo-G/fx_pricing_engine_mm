package com.fixprice.fix;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.List;

/**
 * Connects out to a counterparty (an LP, or our engine from a client's side) and keeps
 * reconnecting until stopped. Sequence numbers continue across reconnects.
 */
public final class FixInitiator implements AutoCloseable {
    private final String host;
    private final int port;
    private final Session session;
    private final FixApplication app;
    private final long reconnectMillis;
    private volatile boolean running;
    private volatile FixConnection current;
    private Thread thread;

    public FixInitiator(String host, int port, SessionConfig cfg, FixApplication app) {
        this(host, port, cfg, app, 1000);
    }

    public FixInitiator(String host, int port, SessionConfig cfg, FixApplication app, long reconnectMillis) {
        this.host = host;
        this.port = port;
        this.session = new Session(cfg);
        this.app = app;
        this.reconnectMillis = reconnectMillis;
    }

    public FixInitiator start() {
        running = true;
        thread = Thread.ofVirtual().name("fix-initiator-" + session.config()).start(this::loop);
        return this;
    }

    public Session session() { return session; }

    public FixConnection connection() { return current; }

    public boolean isLoggedOn() {
        FixConnection c = current;
        return c != null && c.isLoggedOn();
    }

    /** Drop the current connection without logging out (to test recovery). */
    public void dropConnection() {
        FixConnection c = current;
        if (c != null) c.close("dropped on purpose");
    }

    private void loop() {
        while (running) {
            Socket socket = new Socket();
            try {
                socket.connect(new InetSocketAddress(host, port), 5000);
                FixConnection conn = new FixConnection(session, socket, app, null);
                current = conn;
                List<Session.Action> actions = conn.startInitiator();
                conn.run(new Framer(1 << 20), actions);
            } catch (IOException e) {
                Log.debug("initiator " + session.config(), "connect failed: " + e.getMessage());
                try { socket.close(); } catch (IOException ignored) {}
            }
            if (!running) break;
            try {
                Thread.sleep(reconnectMillis);
            } catch (InterruptedException e) {
                break;
            }
        }
    }

    @Override public void close() {
        running = false;
        FixConnection c = current;
        if (c != null) {
            if (c.isLoggedOn()) {
                c.logout("shutting down");
                try { Thread.sleep(100); } catch (InterruptedException ignored) {}
            }
            c.close("initiator stopped");
        }
        if (thread != null) thread.interrupt();
    }
}
