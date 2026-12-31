package com.bdp.feature.ai.service;

import com.bdp.feature.service.FeatureScriptGeneratorService;
import java.util.regex.Pattern;

import static com.bdp.feature.ai.service.AiLocalizedTextBuilder.msg;

/** A duration and an aligned event bucket cover different sets of events. */
record TradeWindow(String literal, long seconds, boolean days, boolean multiple) {
    static final String PENDING = "BUCKET_CONFIRMATION_PENDING";

    static String restate(String loc) {
        return msg(loc,"尚未確認時間邊界。請編輯完整需求，明寫期間及可接受的 UTC 分桶。未產稿。",
                "尚未确认时间边界。请编辑完整需求，写明时段和可接受的 UTC 分桶。未生成草稿。",
                "時間範囲は未確認です。期間と同意する UTC バケットを含む依頼全文を再送してください。未作成です。",
                "No draft. Resubmit the full request with the period and acceptable UTC buckets.");
    }

    private static final Pattern PERIOD = Pattern.compile(
            "(?<![0-9.])([0-9]{1,8})(?:[個个])?(天|日|days?|小[時时]|時間|hours?|hrs?|h|分[鐘钟鍾]|分間?|minutes?|mins?)");
    private static final Pattern PRECISE = Pattern.compile(
            "精[確确]|[嚴严]格|[滑滾滚][窗動动]|完整[0-9]|exact|strict|厳密|截至|截止|asof|迄今|現在|现在");
    private static final Pattern ACCEPT = Pattern.compile(
            "[,。.;、](?:接受utc(小[時时]|分[鐘钟])分桶|iacceptutc(hourly|minute)buckets|utc(時間|分)バケットに同意)$");

    static TradeWindow read(String compact) {
        var m = PERIOD.matcher(compact);
        if (!m.find()) return null;
        String unit = m.group(2);
        boolean days = unit.matches("天|日|days?");
        long multiplier = days ? 86400 : unit.matches("小[時时]|時間|hours?|hrs?|h") ? 3600 : 60;
        return new TradeWindow(m.group(), Long.parseLong(m.group(1)) * multiplier, days, m.find());
    }

    long bucket() {
        return FeatureScriptGeneratorService.resolveRollingBucketDurationMs("ROLLING", seconds) / 1000;
    }

    boolean accepted(String compact) {
        if (multiple || seconds < 60 || seconds > 86400 || PRECISE.matcher(compact).find()
                || seconds % bucket() != 0) return false;
        var m = ACCEPT.matcher(compact);
        if (!m.find()) return false;
        String unit = m.group(1)!=null ? m.group(1) : m.group(2)!=null ? m.group(2) : m.group(3);
        return (bucket()==3600) == unit.matches("小[時时]|hourly|時間");
    }

    // A model cannot silently reinterpret 48 hours as two calendar days or vice versa.
    String check(String loc, String compact, String type, String unit, long proposedSeconds) {
        if (multiple || seconds!=proposedSeconds || !"ROLLING".equals(type)
                || days != "DAY".equalsIgnoreCase(unit)) return explain(loc);
        if (days && seconds == 86400) return oneDayBoundary(loc);
        if (days && seconds > 86400) return null;
        return accepted(compact) ? null : explain(loc);
    }

    static String oneDayBoundary(String loc) {
        return msg(loc,
                "1 日會按 UTC 小時分桶，無法提供單一 UTC 日或精確 24 小時，未產稿。日分桶支援 2 至 365 日。若能接受按小時分桶，請指定 24 小時再核對。",
                "1 日会按 UTC 小时分桶，无法提供单一 UTC 日或精确 24 小时，未生成草稿。日分桶支持 2 至 365 日。如能接受按小时分桶，请指定 24 小时再核对。",
                "1 日は UTC 時間単位で集計され、単一の UTC 日や正確な 24 時間にはなりません。下書きはありません。UTC 日単位は 2～365 日です。時間単位でよければ 24 時間と指定して確認してください。",
                "One day uses UTC hour buckets. It cannot represent one UTC date or exactly 24 hours. No draft. Daily buckets require 2–365 days. If hourly buckets work, request 24 hours for review.");
    }

    String explain(String loc) {
        return explain(loc, false);
    }

    String explain(String loc, boolean interactive) {
        if (multiple || seconds < 60 || seconds > 31536000) return msg(loc,
                "未產稿。請只指定一個 1 分鐘至 365 天的期間，並確認分桶方式。",
                "未生成草稿。请只指定一个 1 分钟到 365 天的时段，并确认分桶方式。",
                "未作成です。1 分～365 日の期間を一つ指定し、バケットを確認してください。",
                "No draft. Specify one period between one minute and 365 days and check its buckets.");
        long size = bucket();
        String boundary = size==86400 ? msg(loc,"UTC 日","UTC 日","UTC 日","UTC day")
                : size==3600 ? msg(loc,"UTC 小時","UTC 小时","UTC 時間","UTC hour")
                : msg(loc,"UTC 分鐘","UTC 分钟","UTC 分","UTC minute");
        String display=literal.replace("鍾","鐘");
        if ("zh-TW".equals(loc)) display=display.replace("小时","小時").replace("个","個").replace("分钟","分鐘");
        if ("zh-CN".equals(loc)) display=display.replace("小時","小时").replace("個","个").replace("分鐘","分钟");
        String start = msg(loc,
                "未產稿。","未生成草稿。","未作成です。","No draft. ") + display + msg(loc,
                " 對應的計算單位為 "," 对应的计算单位为 "," の計算単位は "," uses ") + boundary;
        if (seconds % size != 0) return start + msg(loc,
                "，無法整分，流式與回補起點會不同。若可調整，請改為整數個分桶後重新核對。",
                "，无法整分，实时和回补起点会不同。若可调整，请改为整数个分桶后重新核对。",
                "。端数によりリアルタイムと再計算の開始点が異なります。期間をバケットの整数倍に変更して確認してください。",
                " buckets. A partial bucket gives different live and backfill starts. Resubmit a whole number of buckets if acceptable.");
        long prior = seconds / size - 1;
        String range = msg(loc,
                "。從當前桶起點往前 "+prior+" 桶，至各組最近合格事件（回補至截止時刻），無法精確回推整段時長。",
                "。从当前桶起点往前 "+prior+" 桶，到各组最近合格事件（回补到截止时刻），无法精确回推整段时长。",
                "。現在の区切りから "+prior+" 個前の開始点～各組の最終対象イベント（再計算は締切時刻）で、正確な経過時間とは異なります。",
                " buckets. Start "+prior+" buckets before the current boundary, through each group’s latest eligible event (backfill cutoff for replay). This cannot give an exact elapsed interval.");
        if (size==86400 || days) return start + range + msg(loc,
                "若接受，請編輯完整需求並明寫「近"+seconds/86400+"天」後重送。",
                "如接受，请编辑完整需求并写明“近"+seconds/86400+"天”后重发。",
                "同意する場合、依頼全体を「直近"+seconds/86400+"日」に修正して再送してください。",
                " If acceptable, resubmit the full request specifying "+seconds/86400+" days.");
        if (prior==0) {
            range = msg(loc,
                    "。僅計算本分鐘開始至各組最近合格事件，回補至截止時刻，未涵蓋完整 60 秒。",
                    "。仅计算本分钟开始到各组最近合格事件，回补到截止时刻，未覆盖完整 60 秒。",
                    "。この分の開始から最終対象イベント（再計算は締切）までで、直近 60 秒ではありません。",
                    " buckets. Only this minute up to the latest eligible event (backfill cutoff), not the full 60 seconds.");
        }
        if (prior==1) {
            range = msg(loc,
                    "。只涵蓋前一整桶及當前桶至各組最近合格事件（回補至截止時刻），無法精確回推整段時長。",
                    "。仅包括上一整桶和当前桶到各组最近合格事件（回补到截止时刻），无法精确回推整段时长。",
                    "。直前の区間と現在の区間の最終対象イベントまで（再計算は締切まで）で、指定した経過時間より短くなります。",
                    " buckets. Only the previous bucket and the current one through the latest eligible event (backfill cutoff) are included.");
        }
        if (interactive) return start + range + msg(loc,
                "接受此範圍可產生草稿，或直接修改條件。", "接受此范围可生成草稿，或直接修改条件。",
                "同意すると下書きを作成します。条件も変更できます。", " Accept this range to create a draft or revise the conditions.");
        return start + range + msg(loc,
                "若接受，請移除精確限制，在完整需求末加「，接受"+boundary+"分桶」重送。",
                "如接受，请移除精确限制，在完整需求末加“，接受"+boundary+"分桶”重发。",
                "同意する場合、厳密指定を外して依頼全文の末尾に「、"+boundary+"バケットに同意」を付けて再送してください。",
                " If acceptable, remove exact constraints and append “, I accept "+boundary+(size==3600?"ly":"")+" buckets” to the full request.");
    }
}
