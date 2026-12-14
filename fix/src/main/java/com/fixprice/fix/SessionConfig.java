package com.fixprice.fix;

/**
 * One FIX session, seen from our side.
 *
 * @param senderCompId our CompID (we put it in tag 49)
 * @param targetCompId the counterparty's CompID (tag 56 on what we send)
 * @param resetOnLogon initiator only: ask to reset sequence numbers to 1 at each logon
 */
public record SessionConfig(
        String beginString,
        String senderCompId,
        String targetCompId,
        int heartbeatSecs,
        Role role,
        boolean resetOnLogon) {

    public enum Role { ACCEPTOR, INITIATOR }

    public static SessionConfig acceptor(String us, String them) {
        return new SessionConfig("FIX.4.4", us, them, 30, Role.ACCEPTOR, false);
    }

    public static SessionConfig initiator(String us, String them, int heartbeatSecs) {
        return new SessionConfig("FIX.4.4", us, them, heartbeatSecs, Role.INITIATOR, false);
    }

    /** Key an acceptor uses to find the session for an incoming Logon. */
    public String acceptorKey() {
        return targetCompId + "->" + senderCompId;
    }

    @Override public String toString() {
        return senderCompId + "<->" + targetCompId;
    }
}
