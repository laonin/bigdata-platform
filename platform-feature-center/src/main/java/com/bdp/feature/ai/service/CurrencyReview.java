package com.bdp.feature.ai.service;

import com.bdp.feature.ai.dto.UnsupportedConstraint;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import static com.bdp.feature.ai.service.AiLocalizedTextBuilder.msg;

/** Model diagnostics are not evidence of field availability or consent to mix currencies. */
final class CurrencyReview {
    private CurrencyReview() {}

    private static final Pattern CURRENCY = Pattern.compile(
            "幣|币|通貨|currenc|原貨|換匯|换汇|折算|外貨|fx[_ ]|usd|coin", Pattern.CASE_INSENSITIVE);

    static boolean related(List<UnsupportedConstraint> unsupported, List<String> questions) {
        return questions.stream().anyMatch(CurrencyReview::mentions)
                || unsupported.stream().anyMatch(c -> mentions(c.getReason())
                    || mentions(c.getMissingFieldOrCapability()) || mentions(c.getRequestedConcept()));
    }

    private static boolean mentions(String value) {
        return value != null && CURRENCY.matcher(value).find();
    }

    static String unavailable(String locale, Set<String> fields, Set<String> candidates) {
        if (!fields.contains("currency")) return msg(locale,
                "此來源未映射 currency 欄位。請核對來源欄位，未合併幣別或產稿。",
                "该来源未映射 currency 字段。请核对来源字段，未合并币种或生成草稿。",
                "currency 列が未設定です。ソースを確認してください。通貨の統合や下書き作成はしていません。",
                "The currency field is not mapped. Check the source. No merge or draft.");
        if (!candidates.contains("currency")) return msg(locale,
                "已有 currency 欄位，但尚未核准用於分組。請核對來源的候選維度。未產稿。",
                "已有 currency 字段，但尚未核准用于分组。请核对来源的候选维度。未生成草稿。",
                "currency 列はありますがグループ化は未承認です。候補を確認してください。未作成です。",
                "The currency field exists but is not approved for grouping. Check source dimensions. No draft.");
        return null;
    }

    static String guidance(String loc, String text) {
        boolean by=TradeIntentCheck.byCurrency(text);
        boolean together=TradeIntentCheck.combined(text);
        if (by && together) return msg(loc,
                "同時指定按 currency 分組與合併幣別。請保留一種分組方式，未產稿。",
                "同时指定按 currency 分组和合并币种。请保留一种分组方式，未生成草稿。",
                "currency 別と通貨の統合が両方指定されています。片方を選んでください。未作成です。",
                "Both currency grouping and merging were requested. Keep one grouping choice. No draft.");
        if (by) {
            var scope=TradeScope.read(text);
            String terms=TradeIntentCheck.confirmedTerms(text,scope,loc);
            var window=TradeWindow.read(text);
            String reason=window!=null && !window.days() && !window.accepted(text)
                    ? window.explain(loc)
                    : msg(loc,"未產稿。產生的條件未能完整對應需求，請保留原分組並檢查其餘條件。",
                        "未生成草稿。生成的条件未能完整对应需求，请保留原分组并检查其他条件。",
                        "条件が一致しないため未作成です。通貨別の指定を維持し、他の条件を確認してください。",
                        "No draft. The proposed conditions do not match. Keep the grouping and check the other conditions.");
            return terms+msg(loc,"已指定按 currency 分組，來源支援。","已指定按 currency 分组，来源支持。",
                    "currency 別の指定に対応しています。","Grouping by currency is requested and supported. ")+reason;
        }
        if (together && !by) return msg(loc,
                "已指定不分 currency，未套用其他分組。未產稿，請核對金額單位及匯總方式。",
                "已指定不分 currency，未应用其他分组。未生成草稿，请核对金额单位和汇总方式。",
                "currency 別にしない指定です。単位と集計方法を確認してください。未作成です。",
                "You excluded currency grouping. No draft. Check units and aggregation.");
        if (TradeIntentCheck.conversionRequested(text) && !TradeIntentCheck.nativeAmount(text)) return msg(loc,
                "已指定折算 USD。未產稿，請核對來源的 currency 與核准的美元匯率映射。",
                "已指定折算 USD。未生成草稿，请核对来源的 currency 与核准的美元汇率映射。",
                "USD 換算が指定されています。currency と承認済みの為替レートを確認してください。未作成です。",
                "USD conversion requested. Check the currency field and approved USD rate mapping. No draft.");
        if (TradeIntentCheck.nativeAmount(text)) return msg(loc,
                "已保留不折算的要求。請明確指定金額是否按 currency 分組，未合併或產稿。",
                "已保留不折算的要求。请明确指定金额是否按 currency 分组，未合并或生成草稿。",
                "換算なしの指定です。currency 別に集計するか指定してください。未作成です。",
                "No conversion requested. Specify whether to group amounts by currency. No draft.");
        return msg(loc,"未產稿。請說明金額單位及幣別分組方式，避免混幣比較。",
                "未生成草稿。请说明金额单位及币种分组方式，避免混币比较。",
                "金額の単位と通貨別の集計方法を指定してください。未作成です。",
                "No draft. Specify the amount unit and currency grouping to avoid mixing currencies.");
    }
}
