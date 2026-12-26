package com.ltpo165.app;

import java.nio.charset.StandardCharsets;

/** Reusable raw-byte parser for a synthetic or real power-service dump stream. */
final class PowerDumpParser {
    static final byte[] KEY_EXCLUDING =
            "mLastUserActivityTime(excludingAttention)=".getBytes(StandardCharsets.US_ASCII);
    static final byte[] KEY_PLAIN =
            "mLastUserActivityTime=".getBytes(StandardCharsets.US_ASCII);
    static final byte[] KEY_DENIED =
            "Permission Denial".getBytes(StandardCharsets.US_ASCII);
    private static final long MAX_SAFE_LONG = 900_000_000_000_000_000L;

    private final byte[] line = new byte[256];
    private int lineLen, linesSeen;
    private boolean lineOverflow, denied;
    private long bestExcluding, bestPlain;

    void reset() {
        lineLen = 0;
        linesSeen = 0;
        lineOverflow = false;
        denied = false;
        bestExcluding = bestPlain = -1L;
    }

    void feed(byte[] bytes, int len) {
        int limit = Math.max(0, Math.min(len, bytes.length));
        for (int i = 0; i < limit; i++) {
            byte value = bytes[i];
            if (value == '\n' || value == '\r') {
                finishLine();
            } else if (lineLen < line.length) {
                line[lineLen++] = value;
            } else {
                lineOverflow = true;
            }
        }
    }

    void finish(boolean timedOut) {
        if (!timedOut) {
            finishLine();
        } else if (linesSeen < 3 && containsBytes(line, lineLen, KEY_DENIED)) {
            // A complete denial marker is conclusive. Digits may still be in flight.
            denied = true;
        }
    }

    boolean denied() {
        return denied;
    }

    long value() {
        return bestExcluding > 0 ? bestExcluding : bestPlain;
    }

    // Both fields use uptime milliseconds. Validate after reading so input during IPC counts.
    long valueAt(long completedMs) {
        long timestamp = value();
        return timestamp <= completedMs ? timestamp : -1L;
    }

    private void finishLine() {
        if (lineLen > 0) {
            linesSeen++;
            if (!lineOverflow) {
                if (linesSeen <= 3 && containsBytes(line, lineLen, KEY_DENIED)) denied = true;
                long excluding = extractPositiveLong(line, lineLen, KEY_EXCLUDING);
                if (excluding > bestExcluding) bestExcluding = excluding;
                long plain = extractPositiveLong(line, lineLen, KEY_PLAIN);
                if (plain > bestPlain) bestPlain = plain;
            }
        }
        lineLen = 0;
        lineOverflow = false;
    }

    static boolean containsBytes(byte[] buf, int len, byte[] needle) {
        int limit = len - needle.length;
        for (int i = 0; i <= limit; i++) {
            int j = 0;
            while (j < needle.length && buf[i + j] == needle[j]) j++;
            if (j == needle.length) return true;
        }
        return false;
    }

    static long extractPositiveLong(byte[] line, int len, byte[] key) {
        int limit = len - key.length;
        for (int i = 0; i <= limit; i++) {
            int j = 0;
            while (j < key.length && line[i + j] == key[j]) j++;
            if (j == key.length) {
                if (i > 0) {
                    byte prev = line[i - 1];
                    if ((prev >= 'A' && prev <= 'Z') || (prev >= 'a' && prev <= 'z')
                            || prev == '_') continue;
                }
                int p = i + key.length;
                while (p < len && line[p] == ' ') p++;
                long value = 0;
                boolean digit = false;
                while (p < len) {
                    byte c = line[p];
                    if (c < '0' || c > '9') break;
                    digit = true;
                    if (value > MAX_SAFE_LONG) return -1L;
                    value = value * 10 + (c - '0');
                    p++;
                }
                return digit && value > 0 ? value : -1L;
            }
        }
        return -1L;
    }
}
