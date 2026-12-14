package com.fixprice.fix;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

/** FIX UTCTimestamp formatting: YYYYMMDD-HH:MM:SS.sss */
public final class UtcClock {
    private static final DateTimeFormatter FMT =
            DateTimeFormatter.ofPattern("yyyyMMdd-HH:mm:ss.SSS").withZone(ZoneOffset.UTC);

    private UtcClock() {}

    public static String now() { return FMT.format(Instant.now()); }

    public static String format(Instant t) { return FMT.format(t); }
}
