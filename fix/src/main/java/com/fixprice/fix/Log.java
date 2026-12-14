package com.fixprice.fix;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicLong;

/** Minimal console logging, to keep the platform free of dependencies. */
public final class Log {
    public enum Level { DEBUG, INFO, WARN, OFF }

    public record LogEntry(long id, long timestamp, String level, String who, String msg) {}

    private static volatile Level level = Level.valueOf(System.getProperty("fx.log", "INFO"));
    private static final DateTimeFormatter T = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");

    private static final int MAX_ENTRIES = 1000;
    private static final ConcurrentLinkedDeque<LogEntry> entries = new ConcurrentLinkedDeque<>();
    private static final AtomicLong nextId = new AtomicLong(1);
    private static volatile boolean captureEnabled = false;

    private Log() {}

    public static void setLevel(Level l) { level = l; }
    public static boolean debugEnabled() { return level == Level.DEBUG; }

    public static void enableCapture() { captureEnabled = true; }

    public static void debug(String who, String msg) { log(Level.DEBUG, who, msg); }
    public static void info(String who, String msg) { log(Level.INFO, who, msg); }
    public static void warn(String who, String msg) { log(Level.WARN, who, msg); }

    private static void log(Level l, String who, String msg) {
        if (l.ordinal() < level.ordinal()) return;
        System.out.printf("%s %-5s [%s] %s%n", LocalTime.now().format(T), l, who, msg);
        if (captureEnabled) {
            entries.addLast(new LogEntry(nextId.getAndIncrement(), System.currentTimeMillis(), l.name(), who, msg));
            while (entries.size() > MAX_ENTRIES) entries.pollFirst();
        }
    }

    public static List<LogEntry> since(long afterId, int max) {
        List<LogEntry> result = new ArrayList<>();
        for (LogEntry e : entries) {
            if (e.id() > afterId) {
                result.add(e);
                if (result.size() >= max) break;
            }
        }
        return result;
    }
}
