package com.epam.aidial.core.server.pricing;

import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CacheTtlDurationTest {

    @Test
    void comparesEquivalentDurationsAndLeadingZeros() {
        assertEquals(0, duration("60m").compareTo(duration("1h")));
        assertEquals(0, duration("86400s").compareTo(duration("24h")));
        assertEquals(0, duration("0001d").compareTo(duration("1440m")));
        assertEquals(0, duration("000s").compareTo(duration("0d")));
        assertTrue(duration("12h").compareTo(duration("30m")) > 0);
        assertTrue(duration("1s").compareTo(duration("2s")) < 0);
    }

    @Test
    void equalityAndHashCodeMatchDurationOrdering() {
        CacheTtlDuration hour = duration("1h");
        CacheTtlDuration minutes = duration("60m");
        CacheTtlDuration seconds = duration("03600s");

        assertEquals(hour, hour);
        assertEquals(hour, minutes);
        assertEquals(minutes, seconds);
        assertEquals(hour, seconds);
        assertEquals(hour.hashCode(), minutes.hashCode());
        assertEquals(hour.hashCode(), seconds.hashCode());
        assertNotEquals(hour, duration("59m"));
        assertFalse(hour.equals(null));
        assertFalse(hour.equals("3600"));
        assertEquals(1, new HashSet<>(List.of(hour, minutes, seconds)).size());
        assertEquals(1, new TreeSet<>(List.of(hour, minutes, seconds)).size());
    }

    @Test
    void rejectsMalformedLabels() {
        for (String ttl : new String[]{"", "s", "1", "-1h", "+1h", "1.5h", "1H", "1hr", " 1h", "1h ", "١h"}) {
            assertNull(CacheTtlDuration.parse(ttl), ttl);
        }
    }

    @Test
    void comparesLargeDurationsWithoutOverflow() {
        String days = "9".repeat(50000) + "d";
        String seconds = "1" + "0".repeat(50000) + "s";
        assertTrue(duration(days).compareTo(duration(seconds)) > 0);
        assertNull(CacheTtlDuration.parse("x" + "9".repeat(50000) + "h"));
    }

    @Test
    void agreesWithArbitraryPrecisionArithmetic() {
        Random random = new Random(2542);
        String[] units = {"s", "m", "h", "d"};
        int[] factors = {1, 60, 3600, 86400};
        for (int i = 0; i < 100; i++) {
            BigInteger left = new BigInteger(256, random);
            BigInteger right = new BigInteger(256, random);
            int leftUnit = random.nextInt(units.length);
            int rightUnit = random.nextInt(units.length);
            int expected = left.multiply(BigInteger.valueOf(factors[leftUnit]))
                    .compareTo(right.multiply(BigInteger.valueOf(factors[rightUnit])));
            int actual = duration(left + units[leftUnit]).compareTo(duration(right + units[rightUnit]));
            assertEquals(Integer.signum(expected), Integer.signum(actual));
        }
    }

    private static CacheTtlDuration duration(String ttl) {
        CacheTtlDuration duration = CacheTtlDuration.parse(ttl);
        assertNotNull(duration, ttl);
        return duration;
    }
}
