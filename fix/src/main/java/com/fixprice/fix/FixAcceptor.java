package com.fixprice.fix;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Accepts FIX connections for a fixed set of sessions. Each socket gets its own virtual thread.
 *
 * <p>A session may have only one live connection; a second Logon for it is refused. Sessions keep
 * their sequence numbers across reconnects.
 */
public final class FixAcceptor implements AutoCloseable {
    private final int port;
    private final FixApplication app;
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final Set<String> connected = ConcurrentHashMap.newKeySet();
    private final Set<FixConnection> live = ConcurrentHashMap.newKeySet();
    private ServerSocket server;
    private volatile boolean running;

    public FixAcceptor(int port, List<SessionConfig> configs, FixApplication app) {
        this.port = port;
        this.app = app;
        for (SessionConfig c : configs) sessions.put(c.acceptorKey(), new Session(c));
    }

    public FixAcceptor start() throws IOException {
        server = new ServerSocket();
        server.setReuseAddress(true);
        server.bind(new InetSocketAddress("127.0.0.1".equals(System.getProperty("fx.bind")) ? "127.0.0.1" : "0.0.0.0", port));
        running = true;
        Thread.ofVirtual().name("fix-acceptor-" + port).start(this::acceptLoop);
        Log.info("acceptor", "listening on port " + localPort());
        return this;
    }

    public int localPort() { return server.getLocalPort(); }

    /** Sessions defined on this acceptor, for operations and tests. */
    public Session session(String ourCompId, String theirCompId) {
        return sessions.get(theirCompId + "->" + ourCompId);
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket s = server.accept();
                Thread.ofVirtual().start(() -> handle(s));
            } catch (IOException e) {
                if (running) Log.warn("acceptor", "accept failed: " + e.getMessage());
            }
        }
    }

    private void handle(Socket socket) {
        Framer framer = new Framer(1 << 20);
        FixMessage logon;
        try {
            socket.setSoTimeout(10_000);
            logon = readFirstMessage(socket, framer);
            socket.setSoTimeout(0);
        } catch (IOException | FixDecodeException e) {
            Log.warn("acceptor", "no valid Logon: " + e.getMessage());
            closeQuietly(socket);
            return;
        }
        String key = logon.get(Tags.SENDER_COMP_ID) + "->" + logon.get(Tags.TARGET_COMP_ID);
        Session session = sessions.get(key);
        if (session == null || !Tags.MsgType.LOGON.equals(logon.msgType())) {
            Log.warn("acceptor", "unknown session or not a Logon: " + key);
            closeQuietly(socket);
            return;
        }
        if (!connected.add(key)) {
            Log.warn("acceptor", "session already connected, refusing: " + key);
            closeQuietly(socket);
            return;
        }
        try {
            FixConnection conn = new FixConnection(session, socket, app, () -> connected.remove(key));
            live.add(conn);
            List<Session.Action> actions = conn.processFirst(logon);
            conn.run(framer, actions);
            live.remove(conn);
        } catch (IOException e) {
            connected.remove(key);
            closeQuietly(socket);
        }
    }

    private static FixMessage readFirstMessage(Socket socket, Framer framer) throws IOException, FixDecodeException {
        InputStream in = socket.getInputStream();
        byte[] buf = new byte[4096];
        while (true) {
            byte[] frame = framer.nextFrame();
            if (frame != null) return FixMessage.decode(frame);
            int n;
            try {
                n = in.read(buf);
            } catch (SocketTimeoutException e) {
                throw new IOException("timed out waiting for Logon");
            }
            if (n < 0) throw new IOException("closed before Logon");
            framer.append(buf, 0, n);
        }
    }

    private static void closeQuietly(Socket s) {
        try { s.close(); } catch (IOException ignored) {}
    }

    @Override public void close() {
        running = false;
        for (FixConnection c : live) c.close("acceptor shutting down");
        try { if (server != null) server.close(); } catch (IOException ignored) {}
    }
}
