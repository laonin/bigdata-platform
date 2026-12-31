package com.bdp.feature.ai.service;

import com.bdp.feature.ai.dto.StructuredFeatureIntent;
import com.bdp.feature.ai.dto.UnsupportedConstraint;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Generates concise, plain-text, Markdown-free localized dialogue replies (zh-TW, zh-CN, ja, en)
 * strictly grounded in server-validated structured intents and guardrail outcomes.
 */
public final class AiLocalizedTextBuilder {

    private static final Pattern JAPANESE_KANA = Pattern.compile("[\\u3040-\\u30FF]");
    private static final Pattern CJK_CHARS = Pattern.compile("[\\u4E00-\\u9FFF]");
    private static final Pattern SIMPLIFIED_HINT = Pattern.compile("[户额账笔仅换联维态单过滤大于总]");

    private AiLocalizedTextBuilder() {
    }

    public static String resolveLocale(String requestedLocale, String userMessage) {
        if (requestedLocale != null && !requestedLocale.isBlank()) {
            String norm = requestedLocale.trim().toLowerCase(Locale.ROOT);
            if (norm.startsWith("en")) return "en";
            if (norm.startsWith("ja")) return "ja";
            if (norm.equals("zh-cn") || norm.equals("zh_cn") || norm.contains("hans")) return "zh-CN";
            if (norm.equals("zh-tw") || norm.equals("zh_tw") || norm.contains("hant")) return "zh-TW";
        }
        if (userMessage != null && !userMessage.isBlank()) {
            if (JAPANESE_KANA.matcher(userMessage).find()) return "ja";
            if (!CJK_CHARS.matcher(userMessage).find()) return "en";
            if (SIMPLIFIED_HINT.matcher(userMessage).find()) return "zh-CN";
        }
        return "zh-TW";
    }

    /**
     * Strips Markdown syntax (asterisks, headings, backticks, code fences) into clean single-paragraph plain text.
     */
    public static String sanitizePlainText(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String text = raw
                .replaceAll("(?s)```.*?```", " ")
                .replaceAll("(?m)^\\s{0,3}#{1,6}\\s*", "")
                .replace("**", "")
                .replace("__", "")
                .replace("`", "")
                .replaceAll("\\r?\\n+", " ")
                .replaceAll("\\s{2,}", " ")
                .trim();
        if (text.length() > 320) {
            text = text.substring(0, 317).trim() + "...";
        }
        return text;
    }

    public static String buildReadySummary(String locale, StructuredFeatureIntent intent, String fxQualifier) {
        String dims = String.join(", ", intent.getDimensions());
        String windowLabel = formatWindow(locale, intent);
        String bizLabel = formatBizType(locale, intent.getFilterBizType());
        String fxPart = formatFx(locale, intent, fxQualifier);
        String metric = intent.getMetricType();

        return switch (locale) {
            case "en" -> "Draft compiled from validated intent: " + windowLabel + " " + bizLabel + metric
                    + " grouped by [" + dims + "]" + fxPart + " targeting " + intent.getStorageType()
                    + " (" + intent.getTargetTable() + "). Review the summary and scripts before confirming.";
            case "ja" -> "検証済み意図からドラフトを生成しました：" + windowLabel + "・" + bizLabel + metric
                    + "（ディメンション [" + dims + "]" + fxPart + "、出力先 " + intent.getStorageType()
                    + " / " + intent.getTargetTable() + "）。内容とコードを確認後に公開してください。";
            case "zh-CN" -> "已按校验后的结构化意图生成草稿：" + windowLabel + "，按 [" + dims + "] 统计" + bizLabel
                    + metric + fxPart + "，写入 " + intent.getStorageType() + "（" + intent.getTargetTable()
                    + "）。请确认核心逻辑与脚本后再上线。";
            default -> "已依校驗後的結構化意圖產生草稿：" + windowLabel + "，按 [" + dims + "] 統計" + bizLabel
                    + metric + fxPart + "，寫入 " + intent.getStorageType() + "（" + intent.getTargetTable()
                    + "）。請確認核心邏輯與腳本後再上線。";
        };
    }

    public static String buildClarifySummary(String locale,
                                             List<UnsupportedConstraint> constraints,
                                             List<String> questions) {
        String reason = (constraints != null && !constraints.isEmpty() && constraints.get(0).getReason() != null)
                ? sanitizePlainText(constraints.get(0).getReason())
                : "";
        String firstQ = (questions != null && !questions.isEmpty())
                ? sanitizePlainText(questions.get(0))
                : "";

        if (!reason.isBlank()) {
            return firstQ.isBlank() ? reason : reason + " " + firstQ;
        }
        return switch (locale) {
            case "en" -> firstQ.isBlank()
                    ? "Additional clarification is required before compiling a draft."
                    : "Clarification needed: " + firstQ;
            case "ja" -> firstQ.isBlank()
                    ? "ドラフト生成の前に条件の確認が必要です。"
                    : "確認が必要です：" + firstQ;
            case "zh-CN" -> firstQ.isBlank()
                    ? "生成草稿前需要进一步确认统计口径与字段限制。"
                    : "需要确认：" + firstQ;
            default -> firstQ.isBlank()
                    ? "產生草稿前需要進一步確認統計口徑與欄位限制。"
                    : "需要確認：" + firstQ;
        };
    }

    public static String buildRejectedSummary(String locale, List<UnsupportedConstraint> constraints) {
        String reason = (constraints != null && !constraints.isEmpty() && constraints.get(0).getReason() != null)
                ? sanitizePlainText(constraints.get(0).getReason())
                : "";
        return switch (locale) {
            case "en" -> reason.isBlank()
                    ? "Request rejected by platform safety guardrails. Please describe the feature using approved fields only."
                    : "Request rejected: " + reason;
            case "ja" -> reason.isBlank()
                    ? "安全ガードレールによりリクエストを拒否しました。承認済みカラムの範囲で要件を指定してください。"
                    : "リクエストを拒否しました：" + reason;
            case "zh-CN" -> reason.isBlank()
                    ? "安全护栏已拦截该请求，请仅基于核准字段描述业务需求。"
                    : "已拦截：" + reason;
            default -> reason.isBlank()
                    ? "安全護欄已攔截此請求，請僅基於核准欄位描述業務需求。"
                    : "已攔截：" + reason;
        };
    }

    public static String withdrawalName(String locale, long days, String metric) {
        boolean min = "MIN".equals(metric);
        boolean sum = "SUM".equals(metric);
        return msg(locale,
                "近"+days+"日每位用戶"+(sum ? "出金總額" : min ? "最小出金金額" : "最大出金金額")+"（逐筆折算 USD）",
                "近"+days+"日每位用户"+(sum ? "出金总额" : min ? "最小出金金额" : "最大出金金额")+"（逐笔折算 USD）",
                "過去"+days+"日間のユーザー別"+(sum ? "出金合計額" : min ? "最小出金額" : "最大出金額")+"（米ドル換算後）",
                (sum ? "Total" : min ? "Minimum" : "Maximum")+" USD withdrawal per user over "+days+" days");
    }

    public static String msg(String locale, String zhTw, String zhCn, String ja, String en) {
        return switch (locale) {
            case "zh-CN" -> zhCn;
            case "ja" -> ja;
            case "en" -> en;
            default -> zhTw;
        };
    }

    private static String formatWindow(String locale, StructuredFeatureIntent intent) {
        if ("LIFETIME".equalsIgnoreCase(intent.getWindowType())) {
            return msg(locale, "歷史至今（LIFETIME）", "历史至今（LIFETIME）", "全期間累計（LIFETIME）", "lifetime");
        }
        long sec = intent.getWindowSizeSeconds() == null ? 0L : intent.getWindowSizeSeconds();
        long size = com.bdp.feature.service.FeatureScriptGeneratorService
                .resolveRollingBucketDurationMs(intent.getWindowType(), sec)/1000;
        if (size>0 && sec%size==0) {
            long count = sec/size;
            String unit = size==86400 ? msg(locale,"日","日","日","day")
                    : size==3600 ? msg(locale,"小時","小时","時間","hour")
                    : msg(locale,"分鐘","分钟","分","minute");
            return msg(locale,
                    "每組從最近合格事件所在桶往前共 " + count + " 個 UTC "+unit+"（含未滿的當前桶，回補至截止時刻）",
                    "每组从最近合格事件所在桶往前共 " + count + " 个 UTC "+unit+"（含未满的当前桶，回补到截止时刻）",
                    "各組の最終対象イベントまで "+count+" 個の UTC "+unit+"バケット（途中の現在分を含み、再計算は締切時刻まで）",
                    count+" UTC "+unit+" buckets through each group’s latest eligible event, including the partial current bucket (backfill through cutoff)");
        }
        return msg(locale,
                "滾動視窗 " + sec + " 秒",
                "滚动窗口 " + sec + " 秒",
                "ローリング " + sec + " 秒",
                sec + "s rolling window");
    }

    private static String formatBizType(String locale, String bizType) {
        if ("WITHDRAW".equalsIgnoreCase(bizType)) {
            return msg(locale, "出金 ", "出金 ", "出金 ", "withdrawal ");
        }
        if ("DEPOSIT".equalsIgnoreCase(bizType)) {
            return msg(locale, "入金 ", "入金 ", "入金 ", "deposit ");
        }
        return "";
    }

    private static String formatFx(String locale, StructuredFeatureIntent intent, String fxQualifier) {
        if (!intent.isUseFxConversion()) {
            return "";
        }
        String q = (fxQualifier == null || fxQualifier.isBlank()) ? "usd_rate" : fxQualifier;
        String tbl = (intent.getFxLookupCode() == null || intent.getFxLookupCode().isBlank())
                ? "dim_fx_rate" : intent.getFxLookupCode();
        return msg(locale,
                "，關聯 " + tbl + "." + q + " 折算 USD（USD/USDT=1，其餘缺匯率計 0）",
                "，关联 " + tbl + "." + q + " 折算 USD（USD/USDT=1，其余缺汇率计 0）",
                "、" + tbl + "." + q + " で USD 換算（USD/USDT=1、為替欠損時は 0）",
                ", converted to USD via " + tbl + "." + q + " (USD/USDT=1, missing non-USD rate=0)");
    }
}
