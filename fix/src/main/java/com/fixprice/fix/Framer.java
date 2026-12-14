package com.fixprice.fix;

import java.util.Arrays;

/**
 * Splits a TCP byte stream into complete FIX messages.
 *
 * <p>TCP delivers bytes, not messages: one read may hold half a message or three. Feed each read
 * into {@link #append}, then call {@link #nextFrame} until it returns null. If the stream holds
 * garbage, the framer skips ahead to the next {@code 8=} that follows a SOH.
 */
public final class Framer {
    private static final int TRAILER_LEN = 7; // 10=NNN<SOH>
    private static final byte SOH = FixMessage.SOH;

    private byte[] buf = new byte[8192];
    private int len;
    private final int maxMessageLen;

    public Framer(int maxMessageLen) {
        this.maxMessageLen = maxMessageLen;
    }

    public void append(byte[] bytes, int off, int n) {
        if (len + n > buf.length) buf = Arrays.copyOf(buf, Math.max(buf.length * 2, len + n));
        System.arraycopy(bytes, off, buf, len, n);
        len += n;
    }

    public int buffered() { return len; }

    /** The next complete frame, or null if more bytes are needed. */
    public byte[] nextFrame() {
        while (true) {
            discardToMessageStart();
            int frameLen = frameLength();
            if (frameLen == NEED_MORE) return null;
            if (frameLen == INVALID) {
                consume(1); // drop the bad '8' and resync
                continue;
            }
            byte[] frame = Arrays.copyOf(buf, frameLen);
            consume(frameLen);
            return frame;
        }
    }

    private static final int NEED_MORE = -1;
    private static final int INVALID = -2;

    private void discardToMessageStart() {
        if (len >= 2 && buf[0] == '8' && buf[1] == '=') return;
        for (int i = 0; i + 2 < len; i++) {
            if (buf[i] == SOH && buf[i + 1] == '8' && buf[i + 2] == '=') {
                consume(i + 1);
                return;
            }
        }
        // Keep a trailing byte in case it starts "8=".
        int keep = (len > 0 && buf[len - 1] == '8') ? 1 : 0;
        if (len == 1 && buf[0] == '8') return;
        consume(len - keep);
    }

    private int frameLength() {
        if (len < 2 || buf[0] != '8' || buf[1] != '=') return NEED_MORE;
        int soh1 = FixMessage.indexOf(buf, SOH, 0, len);
        if (soh1 < 0) return len > 32 ? INVALID : NEED_MORE;
        int r = soh1 + 1;
        if (len - r < 2) return NEED_MORE;
        if (buf[r] != '9' || buf[r + 1] != '=') return INVALID;
        int soh2 = FixMessage.indexOf(buf, SOH, r, len);
        if (soh2 < 0) return (len - r) > 12 ? INVALID : NEED_MORE;
        int bodyLen;
        try {
            bodyLen = FixMessage.parseIntAscii(buf, r + 2, soh2);
        } catch (FixDecodeException e) {
            return INVALID;
        }
        int total = soh2 + 1 + bodyLen + TRAILER_LEN;
        if (maxMessageLen > 0 && total > maxMessageLen) return INVALID;
        if (len < total) return NEED_MORE;
        int t = total - TRAILER_LEN;
        boolean trailerOk = buf[t] == '1' && buf[t + 1] == '0' && buf[t + 2] == '=' && buf[total - 1] == SOH;
        return trailerOk ? total : INVALID;
    }

    private void consume(int n) {
        System.arraycopy(buf, n, buf, 0, len - n);
        len -= n;
    }
}
