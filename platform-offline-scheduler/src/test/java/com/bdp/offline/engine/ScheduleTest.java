package com.bdp.offline.engine;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 在顯式時區下驗證固定歷史排程、跨週期及參數邊界。 */
class ScheduleTest {
    private static long time(String instant) { return Instant.parse(instant).toEpochMilli(); }

    @Test
    void fiveAndSixFieldExpressionsAreEquivalentAndExclusive() {
        long start = time("2024-02-29T15:59:00Z");
        var times = Schedule.preview("*/15 * * * *", "Asia/Taipei", start);
        assertEquals(5, times.size());
        assertEquals(time("2024-02-29T16:00:00Z"), times.get(0));
        assertEquals(time("2024-02-29T17:00:00Z"), times.get(4));
        assertEquals(times, Schedule.preview("0 */15 * * * *", "Asia/Taipei", start));
        assertEquals(times.get(1), Schedule.preview("*/15 * * * *", "Asia/Taipei", times.get(0)).get(0));
        assertEquals(times.get(0), Schedule.previous("*/15 * * * *", "Asia/Taipei", times.get(4), -4));
    }

    @Test
    void leapDayAndLastDayAreCalendarBased() {
        long midnight = time("2024-03-01T00:00:00Z");
        assertEquals(time("2024-02-29T00:00:00Z"), Schedule.previous("0 0 0 L * *", "UTC", midnight, -1));
        assertEquals(time("2020-02-29T00:00:00Z"), Schedule.previous("0 0 0 29 2 *", "UTC", midnight, -2));
        assertEquals(midnight, Schedule.previous("0 0 * * * *", "UTC", midnight + 1, -1));
    }

    @Test
    void daylightSavingGapSkipsMissingLocalTime() {
        String zone = "America/New_York";
        long before = time("2024-03-09T07:30:00Z");
        long after = time("2024-03-11T06:30:00Z");
        assertEquals(after, Schedule.preview("0 30 2 * * *", zone, before).get(0));
        assertEquals(before, Schedule.previous("0 30 2 * * *", zone, after, -1));
    }

    @Test
    void repeatedHourHasTwoDistinctSlots() {
        String zone = "America/New_York";
        var times = Schedule.preview("0 30 1 * * *", zone, time("2024-11-03T04:59:59Z"));
        assertEquals(time("2024-11-03T05:30:00Z"), times.get(0));
        assertEquals(time("2024-11-03T06:30:00Z"), times.get(1));
        assertEquals(times.get(0), Schedule.previous("0 30 1 * * *", zone, times.get(1), -1));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "is not cron", "61 * * * *", "0 0 0 31 2 *"})
    void invalidAndImpossibleSchedulesAreRejected(String cron) {
        assertThrows(IllegalArgumentException.class, () -> Schedule.preview(cron, "UTC", 0));
    }

    @Test
    void invalidTimeZoneOrOffsetCannotBecomeSystemDefaults() {
        assertThrows(IllegalArgumentException.class, () -> Schedule.preview("* * * * *", "invalid/zone", 0));
        for (int offset : new int[]{0, 1, -367, Integer.MIN_VALUE}) {
            assertThrows(IllegalArgumentException.class, () -> Schedule.previous("* * * * *", "UTC", 0, offset));
        }
    }

    @Test
    void renderIsReproducibleAtBusinessMidnight() {
        long stamp = time("2024-12-31T16:15:58Z");
        String script = "SELECT '${bizdate}', '${yyyyMMdd}', '${yyyy-MM-dd}', '${hour}', '${region}', ${limit}";
        var custom = Map.of("region", "east_1", "limit", "10");
        assertEquals("SELECT '20250101', '20250101', '2025-01-01', '00', 'east_1', 10",
                Schedule.render(script, custom, "Asia/Taipei", stamp));
        assertEquals("SELECT '20241231', '20241231', '2024-12-31', '16', 'east_1', 10",
                Schedule.render(script, custom, "UTC", stamp));
    }

    @ParameterizedTest
    @ValueSource(strings = {"a';drop table x", "${hour}", "1 + 1", "abc\n", "$(id)", "abc/def"})
    void unsafeSubstitutionIsRejectedEvenWhenQuoted(String value) {
        assertThrows(IllegalArgumentException.class,
                () -> Schedule.render("select '${region}'", Map.of("region", value), "UTC", 0));
    }

    @Test
    void unsupportedPlaceholdersAndSystemOverridesAreRejected() {
        for (String unsafe : new String[]{"${PATH}", "${env.PATH}", "${broken", "${key}", "${}"}) {
            assertThrows(IllegalArgumentException.class, () -> Schedule.render(unsafe, Map.of("key", "DROP"), "UTC", 0));
        }
        assertThrows(IllegalArgumentException.class,
                () -> Schedule.render("${hour}", Map.of("hour", "13"), "UTC", 0));
    }
}
