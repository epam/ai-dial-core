package com.epam.aidial.core.server.pricing;

import javax.annotation.Nullable;

/** A cache TTL as a canonical, arbitrary-precision count of seconds. */
final class CacheTtlDuration implements Comparable<CacheTtlDuration> {

    private final String seconds;

    private CacheTtlDuration(String seconds) {
        this.seconds = seconds;
    }

    @Nullable
    static CacheTtlDuration parse(String ttl) {
        if (ttl.length() < 2) {
            return null;
        }
        int multiplier = switch (ttl.charAt(ttl.length() - 1)) {
            case 's' -> 1;
            case 'm' -> 60;
            case 'h' -> 3600;
            case 'd' -> 86400;
            default -> 0;
        };
        if (multiplier == 0) {
            return null;
        }

        String seconds = multiplyTtlDigitsToSeconds(ttl, multiplier);
        return seconds == null ? null : new CacheTtlDuration(seconds);
    }

    @Nullable
    private static String multiplyTtlDigitsToSeconds(String ttl, int multiplier) {
        // The last character is the unit. Direct decimal multiplication keeps the work linear on the event loop.
        StringBuilder seconds = new StringBuilder(ttl.length() + 5);
        int carry = 0;
        for (int i = ttl.length() - 2; i >= 0 || carry > 0; i--) {
            int digit = i >= 0 ? ttl.charAt(i) - '0' : 0;
            if (digit < 0 || digit > 9) {
                return null;
            }
            int product = digit * multiplier + carry;
            seconds.append((char) ('0' + product % 10));
            carry = product / 10;
        }
        while (seconds.length() > 1 && seconds.charAt(seconds.length() - 1) == '0') {
            seconds.setLength(seconds.length() - 1);
        }
        return seconds.reverse().toString();
    }

    @Override
    public int compareTo(CacheTtlDuration other) {
        int length = Integer.compare(seconds.length(), other.seconds.length());
        return length == 0 ? seconds.compareTo(other.seconds) : length;
    }

    @Override
    public boolean equals(Object obj) {
        return this == obj || obj instanceof CacheTtlDuration other && seconds.equals(other.seconds);
    }

    @Override
    public int hashCode() {
        return seconds.hashCode();
    }
}
