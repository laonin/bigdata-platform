package com.bdp.offline.engine;

import org.springframework.scheduling.support.CronExpression;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.LongPredicate;
import java.util.regex.Pattern;

/** 只依賴排定的 UTC 毫秒與版本化時區，不使用執行節點時鐘或預設語系。 */
public final class Schedule {
    private static final int PREVIEW_SIZE = 5;
    private static final int CHECK_FIRES = 32;
    private static final int MAX_LOOKBACK = 366;
    private static final int MAX_RENDERED_CHARS = 1_048_576;
    private static final Pattern KEY = Pattern.compile("[A-Za-z_][A-Za-z_0-9]{0,63}");
    private static final Pattern NUMBER = Pattern.compile("[0-9]{1,38}");
    private static final Pattern TEXT = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_-]{0,127}");
    private static final DateTimeFormatter HOUR = DateTimeFormatter.ofPattern("HH", Locale.ROOT);
    private static final DateTimeFormatter COMPACT_DATE = DateTimeFormatter.ofPattern("uuuuMMdd", Locale.ROOT);

    private Schedule() {}

    /**
     * 回傳嚴格晚於業務時刻的五個觸發點。五欄 Cron 補零秒，六欄直接交給 Spring。
     * @param cron 分鐘或秒級排程
     * @param zone IANA 時區
     * @param bizTime 邏輯業務時間，UTC 毫秒
     * @return 各時刻的 UTC 毫秒，夏令時間回撥可有相同鐘面時間但不同 UTC 值
     * @throws IllegalArgumentException 時區、表達式無效或無可達時刻
     */
    public static List<Long> preview(String cron, String zone, long bizTime) {
        return fires(parse(cron), Instant.ofEpochMilli(bizTime).atZone(zoneId(zone)), PREVIEW_SIZE);
    }

    /**
     * Bounded publication check, separate from the five visible preview points.
     * For dense schedules also sample the first actual fire on each of the next
     * seven local days. Never infer a fire by adding 24 hours across a DST change.
     */
    public static List<Long> alignmentWindow(String cron,String zone,long after) {
        CronExpression schedule = parse(cron);
        ZonedDateTime start = Instant.ofEpochMilli(after).atZone(zoneId(zone));
        var times = new TreeSet<>(fires(schedule,start,CHECK_FIRES));
        for (int day=1; day<=7; day++) {
            var midnight = start.toLocalDate().plusDays(day).atStartOfDay(start.getZone());
            if (midnight.toInstant().toEpochMilli() <= times.last()) continue;
            times.add(next(schedule,midnight.minusSeconds(1)).toInstant().toEpochMilli());
        }
        return List.copyOf(times);
    }

    private static List<Long> fires(CronExpression schedule,ZonedDateTime cursor,int count) {
        List<Long> result = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            cursor = next(schedule, cursor);
            result.add(cursor.toInstant().toEpochMilli());
        }
        return List.copyOf(result);
    }

    /**
     * 依真實 Cron 觸發點反查，不以固定毫秒減法推斷跨日、月底、閏年或時區切換。
     * @param cron 所依賴任務的版本化排程
     * @param zone 該任務時區
     * @param bizTime 當期業務時刻，UTC 毫秒
     * @param negativeOffset 歷史偏移，允許 -1 至 -366
     * @return 嚴格早於當期的目標觸發點，UTC 毫秒
     * @throws IllegalArgumentException 不合法的排程、時區、偏移或找不到歷史時刻
     */
    public static long previous(String cron, String zone, long bizTime, int negativeOffset) {
        if (negativeOffset >= 0 || negativeOffset < -MAX_LOOKBACK) {
            throw new IllegalArgumentException("跨週期偏移須在 -366 至 -1 之間");
        }
        CronExpression schedule = parse(cron);
        ZoneId id = zoneId(zone);
        long ceiling = Instant.ofEpochMilli(bizTime).minusNanos(1).getEpochSecond();
        for (int i = 0; i > negativeOffset; i--) {
            ceiling = lastFire(schedule, id, ceiling) - 1;
        }
        return Math.multiplyExact(ceiling + 1, 1000L);
    }

    /** Match the exact UTC instant, including both occurrences of a repeated clock hour. */
    public static boolean matches(String cron, String zone, long time) {
        return matcher(cron,zone).test(time);
    }

    /** Compile once per calendar rather than parsing a Cron for every comparison. */
    public static LongPredicate matcher(String cron,String zone) {
        CronExpression schedule = parse(cron);
        ZoneId id = zoneId(zone);
        return time -> time % 1000 == 0 && next(schedule,Instant.ofEpochMilli(time).minusSeconds(1)
                .atZone(id)).toInstant().toEpochMilli() == time;
    }

    private static long lastFire(CronExpression schedule, ZoneId zone, long ceiling) {
        // Spring 僅提供 next。以 UTC 秒為座標，從一分鐘開始倍增視窗，
        // 再二分尋找最後一個「此秒起至上界仍有觸發點」的位置，避免逐秒掃描。
        long width = 60;
        long hi = ceiling + 1;
        long lo = hi - width;
        while (!hasFire(schedule, zone, lo, ceiling)) {
            if (width >= Duration.ofDays(366L * 32).toSeconds()) {
                throw new IllegalArgumentException("排程在歷史搜尋範圍內無觸發點");
            }
            width *= 2;
            lo = hi - width;
        }
        while (hi - lo > 1) {
            long mid = lo + (hi - lo) / 2;
            if (hasFire(schedule, zone, mid, ceiling)) lo = mid;
            else hi = mid;
        }
        return lo;
    }

    private static boolean hasFire(CronExpression schedule, ZoneId zone, long start, long ceiling) {
        ZonedDateTime before = Instant.ofEpochSecond(start - 1).atZone(zone);
        return next(schedule, before).toEpochSecond() <= ceiling;
    }

    private static ZonedDateTime next(CronExpression schedule, ZonedDateTime cursor) {
        ZonedDateTime next = schedule.next(cursor);
        if (next == null || !next.isAfter(cursor)) throw new IllegalArgumentException("Cron 無有效後續時刻");
        return next;
    }

    private static CronExpression parse(String cron) {
        if (cron == null || cron.isBlank() || cron.length() > 256) throw new IllegalArgumentException("Cron 長度無效");
        String[] fields = cron.strip().split("\\s+");
        return CronExpression.parse((fields.length == 5 ? "0 " : "") + String.join(" ", fields));
    }

    private static ZoneId zoneId(String zone) {
        if (zone == null) throw new IllegalArgumentException("必須指定時區");
        try {
            return ZoneId.of(zone);
        } catch (DateTimeException failure) {
            throw new IllegalArgumentException("時區無效", failure);
        }
    }

    /**
     * 一次性渲染白名單參數，既不讀取系統屬性或環境，也不遞迴解析替換值。
     * @param script 版本中的腳本
     * @param params 自訂參數，裸值僅接受十進位數字，文字須置於一對引號之間
     * @param zone 版本中的業務時區
     * @param bizTime 固定的邏輯業務時刻，UTC 毫秒
     * @return 與實際執行時刻無關的腳本文本
     * @throws IllegalArgumentException 參數缺失、型別不符、覆寫內建參數或結果過大
     */
    public static String render(String script, Map<String,String> params, String zone, long bizTime) {
        if (script == null || script.length() > MAX_RENDERED_CHARS) throw new IllegalArgumentException("腳本長度無效");
        ZonedDateTime time = Instant.ofEpochMilli(bizTime).atZone(zoneId(zone));
        String date = COMPACT_DATE.format(time);
        Map<String,String> builtins = Map.of("bizdate", date, "yyyyMMdd", date,
                "yyyy-MM-dd", time.toLocalDate().toString(), "hour", HOUR.format(time));
        Map<String,String> custom = params == null ? Map.of() : params;
        custom.forEach((name, value) -> {
            if (name == null || !KEY.matcher(name).matches() || builtins.containsKey(name)
                    || value == null || !TEXT.matcher(value).matches()) {
                throw new IllegalArgumentException("自訂參數名稱或值無效");
            }
        });
        StringBuilder rendered = new StringBuilder(script.length());
        int cursor = 0;
        int start;
        while ((start = script.indexOf("${", cursor)) >= 0) {
            int end = script.indexOf('}', start + 2);
            if (end < 0 || end - start > 66) throw new IllegalArgumentException("參數格式錯誤");
            String key = script.substring(start + 2, end);
            String value = builtins.get(key);
            if (value == null) {
                if (!KEY.matcher(key).matches()) throw new IllegalArgumentException("參數名稱無效");
                value = custom.get(key);
                if (value == null) throw new IllegalArgumentException("缺少必要參數 " + key);
                if (!NUMBER.matcher(value).matches() && !quoted(script, start, end)) {
                    throw new IllegalArgumentException("文字參數須完整置於引號內 " + key);
                }
            }
            rendered.append(script, cursor, start).append(value);
            cursor = end + 1;
            if (rendered.length() + script.length() - cursor > MAX_RENDERED_CHARS) {
                throw new IllegalArgumentException("渲染結果過長");
            }
        }
        return rendered.append(script, cursor, script.length()).toString();
    }

    private static boolean quoted(String script, int start, int end) {
        if (start == 0 || end + 1 >= script.length()) return false;
        char quote = script.charAt(start - 1);
        return (quote == '\'' || quote == '"') && script.charAt(end + 1) == quote;
    }
}
