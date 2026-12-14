package com.fixprice.fix;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * One FIX tag=value message.
 *
 * <p>BeginString (8) and MsgType (35) are stored separately; BodyLength (9) and CheckSum (10)
 * are always computed on encode and verified on decode, so they can never be stale. Fields keep
 * their order, which keeps repeating groups intact.
 */
public final class FixMessage {
    public static final byte SOH = 0x01;

    public record Field(int tag, String value) {}

    private final String beginString;
    private final String msgType;
    private final List<Field> fields = new ArrayList<>();

    public FixMessage(String beginString, String msgType) {
        this.beginString = beginString;
        this.msgType = msgType;
    }

    /** A body-only message; the session fills in BeginString and the header. */
    public static FixMessage of(String msgType) {
        return new FixMessage("", msgType);
    }

    public String beginString() { return beginString; }
    public String msgType() { return msgType; }
    public List<Field> fields() { return Collections.unmodifiableList(fields); }

    public FixMessage add(int tag, Object value) {
        if (tag == Tags.BEGIN_STRING || tag == Tags.BODY_LENGTH || tag == Tags.MSG_TYPE || tag == Tags.CHECKSUM) {
            throw new IllegalArgumentException("tag " + tag + " is managed by FixMessage");
        }
        fields.add(new Field(tag, String.valueOf(value)));
        return this;
    }

    /** First value for tag, or null. */
    public String get(int tag) {
        for (Field f : fields) if (f.tag == tag) return f.value;
        return null;
    }

    public boolean has(int tag) { return get(tag) != null; }

    public long getLong(int tag, long dflt) {
        String v = get(tag);
        if (v == null) return dflt;
        try { return Long.parseLong(v); } catch (NumberFormatException e) { return dflt; }
    }

    public double getDouble(int tag, double dflt) {
        String v = get(tag);
        if (v == null) return dflt;
        try { return Double.parseDouble(v); } catch (NumberFormatException e) { return dflt; }
    }

    public boolean getFlag(int tag) { return "Y".equals(get(tag)); }

    /** Encode to wire bytes, computing BodyLength and CheckSum. */
    public byte[] encode() {
        ByteArrayOutputStream body = new ByteArrayOutputStream(64 + fields.size() * 16);
        writeField(body, Tags.MSG_TYPE, msgType);
        for (Field f : fields) writeField(body, f.tag, f.value);

        ByteArrayOutputStream out = new ByteArrayOutputStream(body.size() + 32);
        writeField(out, Tags.BEGIN_STRING, beginString);
        writeField(out, Tags.BODY_LENGTH, Integer.toString(body.size()));
        out.writeBytes(body.toByteArray());
        int sum = checksum(out.toByteArray(), out.size());
        writeField(out, Tags.CHECKSUM, String.format("%03d", sum));
        return out.toByteArray();
    }

    /** Decode and fully validate one complete message. */
    public static FixMessage decode(byte[] bytes) throws FixDecodeException {
        int n = bytes.length;
        if (n == 0 || bytes[n - 1] != SOH) throw new FixDecodeException("message does not end with SOH");

        List<int[]> raw = new ArrayList<>(); // {tag, start, valueStart, valueEnd}
        int pos = 0;
        while (pos < n) {
            int end = indexOf(bytes, SOH, pos, n);
            int eq = indexOf(bytes, (byte) '=', pos, end);
            if (eq < 0) throw new FixDecodeException("malformed field at byte " + pos);
            int tag = parseIntAscii(bytes, pos, eq);
            if (tag <= 0) throw new FixDecodeException("bad tag at byte " + pos);
            raw.add(new int[] {tag, pos, eq + 1, end});
            pos = end + 1;
        }
        if (raw.size() < 4) throw new FixDecodeException("too few fields");
        expectTag(raw, 0, Tags.BEGIN_STRING);
        expectTag(raw, 1, Tags.BODY_LENGTH);
        expectTag(raw, 2, Tags.MSG_TYPE);
        int[] last = raw.get(raw.size() - 1);
        if (last[0] != Tags.CHECKSUM) throw new FixDecodeException("missing CheckSum (10)");

        int declaredLen = parseIntAscii(bytes, raw.get(1)[2], raw.get(1)[3]);
        int actualLen = last[1] - raw.get(2)[1];
        if (declaredLen != actualLen) {
            throw new FixDecodeException("BodyLength says " + declaredLen + ", body is " + actualLen);
        }
        if (last[3] - last[2] != 3) throw new FixDecodeException("CheckSum must be 3 digits");
        int declaredSum = parseIntAscii(bytes, last[2], last[3]);
        int computed = checksum(bytes, last[1]);
        if (declaredSum != computed) {
            throw new FixDecodeException("CheckSum says " + declaredSum + ", computed " + computed);
        }

        FixMessage m = new FixMessage(str(bytes, raw.get(0)), str(bytes, raw.get(2)));
        for (int i = 3; i < raw.size() - 1; i++) {
            int[] f = raw.get(i);
            m.fields.add(new Field(f[0], str(bytes, f)));
        }
        return m;
    }

    /** Sum of the first len bytes modulo 256. */
    public static int checksum(byte[] bytes, int len) {
        int sum = 0;
        for (int i = 0; i < len; i++) sum += bytes[i] & 0xFF;
        return sum & 0xFF;
    }

    /** Readable form with | in place of SOH, for logs. */
    public String toPipeString() {
        return new String(encode(), StandardCharsets.US_ASCII).replace((char) SOH, '|');
    }

    @Override public String toString() { return toPipeString(); }

    private static void writeField(ByteArrayOutputStream out, int tag, String value) {
        out.writeBytes(Integer.toString(tag).getBytes(StandardCharsets.US_ASCII));
        out.write('=');
        out.writeBytes(value.getBytes(StandardCharsets.UTF_8));
        out.write(SOH);
    }

    private static void expectTag(List<int[]> raw, int i, int tag) throws FixDecodeException {
        if (raw.get(i)[0] != tag) {
            throw new FixDecodeException("expected tag " + tag + " at position " + i + ", found " + raw.get(i)[0]);
        }
    }

    static int indexOf(byte[] b, byte target, int from, int to) {
        for (int i = from; i < to; i++) if (b[i] == target) return i;
        return -1;
    }

    static int parseIntAscii(byte[] b, int from, int to) throws FixDecodeException {
        if (from >= to || to - from > 9) throw new FixDecodeException("bad integer at byte " + from);
        int v = 0;
        for (int i = from; i < to; i++) {
            int d = b[i] - '0';
            if (d < 0 || d > 9) throw new FixDecodeException("bad integer at byte " + from);
            v = v * 10 + d;
        }
        return v;
    }

    private static String str(byte[] b, int[] f) {
        return new String(b, f[2], f[3] - f[2], StandardCharsets.UTF_8);
    }
}
