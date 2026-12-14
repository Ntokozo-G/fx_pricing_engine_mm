package com.fixprice.fix;

/**
 * Callbacks from the FIX layer to business code. They run on the connection's reader thread:
 * keep them short, and hand work to your own thread or event loop.
 */
public interface FixApplication {
    default void onLogon(FixConnection connection) {}

    /** An application-level message (anything but session admin messages). */
    void onMessage(FixConnection connection, FixMessage message);

    default void onLogout(FixConnection connection, String reason) {}
}
