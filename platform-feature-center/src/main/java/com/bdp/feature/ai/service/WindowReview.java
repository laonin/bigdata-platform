package com.bdp.feature.ai.service;

import com.bdp.feature.ai.dto.AiDialogueTurnResponse;
import com.bdp.feature.ai.dto.LlmDialogueOutput;
import com.bdp.feature.ai.dto.StructuredFeatureIntent;
import com.bdp.feature.dto.CrossSourceMetadataContext;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.*;
import java.util.regex.Pattern;

import static com.bdp.feature.ai.service.AiLocalizedTextBuilder.msg;

/** Only fully consumed edits may borrow an already checked scope. No draft or model context lives here. */
record WindowReview(Binding binding, Terms terms, String offerId, Integer draftRevision) {
    // Private turn diagnostics. Never read these from model/user text or send them to a provider.
    static final String PREFIX = "@window-review-v1:";
    static final String NATIVE_PENDING = PREFIX+"native-pending";
    static boolean nativeMarker(String diagnostics) {
        return diagnostics!=null && diagnostics.contains(NATIVE_PENDING);
    }

    record Binding(Long environment, String session, int turn, String skill, Long source, Long sink, Long job,
                   AiDialogueTurnResponse.ReviewVersions versions, Long rates, int rateRevision) {
        static Binding of(Long env, String sid, int turn, String skill, Long source, Long sink, Long job,
                          AiDialogueTurnResponse.ReviewVersions versions, CrossSourceMetadataContext ctx) {
            if (versions == null || source == null || sink == null) return null;
            var rates = UsdWithdrawalRule.rates(ctx);
            var r = rates.size()==1 && UsdWithdrawalRule.singleRate(rates.get(0)) ? rates.get(0) : null;
            return new Binding(env, sid, turn, skill, source, sink, job, versions,
                    r == null ? null : r.getDatasourceId(), r == null ? 0 : r.getVersion());
        }
    }

    static WindowReview restore(ObjectMapper mapper, List<String> diagnostics, Binding expected) {
        if (expected == null || diagnostics.isEmpty()) return null;
        String tail = diagnostics.get(diagnostics.size()-1);
        if (tail.equals(NATIVE_PENDING) || !tail.startsWith(PREFIX)) return null;
        try {
            var saved = mapper.readValue(tail.substring(PREFIX.length()), WindowReview.class);
            return expected.equals(saved.binding) && saved.terms != null ? saved : null;
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            return null;
        }
    }

    private static final String DIR = "提款|提[現现]|出金|入金|充值|存款";
    private static final String PERIOD = "(?:往前|[過过]去|最近|近|直近|last)?(?:[滾滚][動动])?[1-9][0-9]{0,3}(?:[個个])?(?:小[時时]|時間|hours?|分[鐘钟鍾]|分|minutes?)";
    private static final String KEEP = "(?:,?(?:保留(?:先前|原[來来])?(?:其他|其[餘余])(?:[設设]定|[條条]件|口[徑径])?|(?:其他|其[餘余])(?:[條条]件|口[徑径])?(?:不[變变]|保留)|keeptherest|他はそのまま))?";
    private static final Pattern RANGE = Pattern.compile("(?:(?:時間|时间|期間|窗口|range)?(?:改[成為为]|換成|换成|changeto|変更)|改用)?("+PERIOD+")"+KEEP);
    private static final Pattern CHANGE = Pattern.compile("(?:(?:交易|方向|交易[類类]型)?(?:改[成為为]|換成|换成)|changeto|変更)("
            +DIR+"|deposit|withdrawal)"+KEEP);
    private static final Pattern DIMENSION = Pattern.compile(
            "(?:(再?加(?:上|入)?|增加|新增|add|追加)|(移除|去掉|取消|刪除|删除|remove|削除))"
            + "(渠道|channel|チャネル|user_id|用[戶户]|使用者|ユーザー)(?:[維维]度|分[組组])?"+KEEP);
    private static final String PLEASE = "(?:[請请]?(?:[幫帮]我)?|麻[煩烦](?:[幫帮]我)?)";
    private static final String END_EDIT = "(?:就好|即可)?" + KEEP;
    private static final Pattern DAILY = Pattern.compile(PLEASE
            + "(?:(?:把|將|将)?(?:[時时][間间](?:[範范][圍围])?|期[間间]|[週周]期|天[數数]|窗口),?" + PLEASE + ")?"
            + "(?:改[為为成到]|修改[為为]|[換换]成|調整為|调整为|changeto|変更)(?:最近|近|[過过]去|直近|last)?"
            + "[1-9][0-9]{0,2}(?:[天日]|days?)" + END_EDIT);
    static final String AMOUNT_METRIC = "(?:[單单][筆笔])?(?:最[大小高低](?:一[筆笔])?(?:金[額额]|值)?|金[額额]最[大小高低]值)"
            + "|[總总]金?[額额]|累[計计]金[額额]|金[額额](?:加[總总]|合[計计])";
    private static final Pattern METRIC = Pattern.compile(PLEASE
            + "(?:(?:不用|不要|不再)(?:找|取|算|看|[統统][計计])?(?<old>" + AMOUNT_METRIC + "),?)?"
            + "(?:(?:指[標标]|口[徑径])" + PLEASE + ")?(?:改算|改看|改用|改[成為为](?:取|算|[統统][計计])?)"
            + "(?<next>" + AMOUNT_METRIC + ")" + END_EDIT);

    static String aggregation(String phrase) {
        if (phrase.contains("最大") || phrase.contains("最高") || phrase.contains("峰值") || phrase.contains("max")) return "MAX";
        if (phrase.contains("最小") || phrase.contains("最低") || phrase.contains("min")) return "MIN";
        return "SUM";
    }
    // Removing FX alone is not permission to pool amounts across different currencies.
    private static final String END_FX = "(?:取消|不再|不用|不)(?:折(?:算|合)?(?:美元|usd|u)?|[換换](?:算|[匯汇])(?:美元|usd|u)?)";
    private static final String BY_CURRENCY = "(?:改(?:成|[為为])?)?按(?:原?[幣币][種种別别]|原[幣币]|currency)分[組组開开]";
    private static final Pattern TO_NATIVE = Pattern.compile(PLEASE + "(?:" + END_FX + ",?" + BY_CURRENCY
            + "|" + BY_CURRENCY + ",?" + END_FX + ")" + END_EDIT);
    private static final Pattern TO_USD = Pattern.compile(
            "(?:取消|移除|不再按)原[幣币](?:分[組组])?,?(?:改[為为成]|改用)?(?:逐[筆笔])?(?:折(?:算|合)?|[換换]算)(?:成|[為为])?(?:美元|usd|u)"+KEEP);

    static boolean nativeEdit(String text) {
        return TO_NATIVE.matcher(text).matches();
    }

    static boolean amountEdit(String text) {
        return METRIC.matcher(text).matches();
    }

    static boolean explicitEdit(String text) {
        return DIMENSION.matcher(text).matches() || DAILY.matcher(text).matches() || amountEdit(text) || nativeEdit(text)
                || BoundAmountEdit.parse(text)!=null || TO_USD.matcher(text).matches()
                || CHANGE.matcher(text).matches() || RANGE.matcher(text).matches();
    }

    static boolean dependent(String text) {
        return explicitEdit(text) || text.matches(".*(?:其他不[變变]|保留|其[餘余]|新增|增加|再加|移除|去掉|改[為为成]|取消|維度|维度|keeptherest|instead|変更|追加).*");
    }

    static String uncertain(String locale) {
        return msg(locale, "未產稿。無法安全沿用前一輪分組。請核對來源和幣別，未合併任何原幣。",
                "未生成草稿。无法安全沿用上一轮分组。请核对来源和币种，未合并任何原币。",
                "前のグループ条件を引き継げません。ソースと通貨を確認してください。通貨の統合や下書き作成はしていません。",
                "No draft. The previous grouping could not be carried over safely. Review the source and currency. No currencies were merged.");
    }

    static boolean accepts(String text) {
        return UsdWithdrawalRule.compact(text).matches("接受(?:utc分桶)?|同意|accept|iaccept(?:utcbuckets)?|同意します|utcバケットに同意");
    }

    record Terms(String direction, String metric, List<String> dims, boolean fx, TradeWindow window) {
        static Terms from(StructuredFeatureIntent i) {
            if (i==null || !"ROLLING".equals(i.getWindowType()) || !"amount".equals(i.getAmountField())
                    || i.getWindowSizeSeconds()==null || !i.getAdditionalFilterFields().isEmpty()) return null;
            return new Terms(i.getFilterBizType(),i.getMetricType(),i.getDimensions(),i.isUseFxConversion(),
                    new TradeWindow(i.getWindowValue()+i.getWindowUnit(),i.getWindowSizeSeconds(),"DAY".equals(i.getWindowUnit()),false));
        }

        Terms edit(String compact) {
            return edit(compact, true);
        }

        Terms edit(String compact, boolean verifiedDraft) {
            if (DAILY.matcher(compact).matches()) return new Terms(direction,metric,dims,fx,TradeWindow.read(compact));
            if (TO_USD.matcher(compact).matches() && dims.contains("currency") && !metric.equals("COUNT"))
                return new Terms(direction,metric,dims.stream().filter(d->!d.equals("currency")).toList(),true,window);
            if (nativeEdit(compact)) {
                if (!fx || metric.equals("COUNT") || dims.contains("currency")) return null;
                var grouped = new ArrayList<>(dims);
                grouped.add("currency");
                return new Terms(direction,metric,List.copyOf(grouped),false,window);
            }
            var aggregate = METRIC.matcher(compact);
            if (aggregate.matches()) {
                // This edit keeps the existing amount unit and time boundary. A negated
                // previous aggregation must actually match the reviewed revision.
                if (!window.days() || metric.equals("COUNT") || aggregate.group("old")!=null
                        && !metric.equals(aggregation(aggregate.group("old")))) return null;
                String next = aggregation(aggregate.group("next"));
                return metric.equals(next) ? null : new Terms(direction,next,dims,fx,window);
            }
            var amount = BoundAmountEdit.parse(compact);
            if (amount!=null) return amount.apply(this, verifiedDraft);
            var dim = DIMENSION.matcher(compact);
            if (dim.matches()) {
                String key = dim.group(3).matches("渠道|channel|チャネル") ? "channel" : "user_id";
                var changed = new ArrayList<>(dims);
                if (dim.group(1)!=null) {
                    if (changed.contains(key)) return null;
                    changed.add(key);
                } else if (!changed.remove(key)) return null;
                return new Terms(direction,metric,List.copyOf(changed),fx,window);
            }
            var time = RANGE.matcher(compact);
            if (time.matches()) return new Terms(direction,metric,dims,fx,TradeWindow.read(time.group(1)));
            var change = CHANGE.matcher(compact);
            if (change.matches()) return new Terms(TradeScope.read(change.group(1)).direction().name(),metric,dims,fx,window);
            return null;
        }

        boolean supported() {
            return window!=null && !window.multiple() && window.seconds()>=60
                    && (window.days() ? window.seconds()<=365L*86400 && window.seconds()%86400==0 : window.seconds()<=86400)
                    && window.seconds()%window.bucket()==0 && Set.of("DEPOSIT","WITHDRAW").contains(direction)
                    && List.of("COUNT","MIN","MAX","SUM").contains(metric)
                    && !dims.isEmpty() && Set.of("user_id","channel","currency").containsAll(dims)
                    && (metric.equals("COUNT") ? !fx : fx != dims.contains("currency"));
        }

        LlmDialogueOutput proposal(CrossSourceMetadataContext ctx, Binding binding) {
            var source = ctx.getKafkaSources().stream().filter(s -> binding.source.equals(s.getDatasourceId())).findFirst();
            if (source.isEmpty() || fx && binding.rates==null) return null;
            var intent = new StructuredFeatureIntent();
            intent.setSourceDatasourceCode(source.get().getDatasourceCode());
            intent.setSourceTable(StructuredIntentValidator.resolveTableName(source.get()));
            intent.setDimensions(dims);
            intent.setWindowType("ROLLING");
            boolean hours = window.seconds()%3600==0;
            intent.setWindowUnit(window.days()?"DAY":hours?"HOUR":"MINUTE");
            intent.setWindowValue(Math.toIntExact(window.seconds()/(window.days()?86400:hours?3600:60)));
            intent.setFilterBizType(direction);
            intent.setMetricType(metric);
            intent.setAmountField("amount");
            if (fx) {
                intent.setUseFxConversion(true);
                intent.setFxLookupCode(UsdWithdrawalRule.rates(ctx).get(0).getDatasourceCode());
                intent.setTargetCurrency("USD");
            }
            var out = new LlmDialogueOutput();
            out.setAction("PRODUCE_INTENT");
            out.setIntent(intent);
            return out;
        }

        // Server-side normalized specification, separately from the immutable human turn.
        String specification() {
            String period=window.days() ? window.seconds()/86400+"天" : window.literal();
            return "近"+period+"按"+String.join("與",dims)+"統計"+(direction.equals("DEPOSIT")?"入金":"出金")
                    +(metric.equals("COUNT")?"COUNT(1)":metric+"(amount)")+(fx?"逐筆折USD":dims.contains("currency")?"按原幣分組不換匯":"")
                    +(window.days()?"":"，接受UTC"+(window.bucket()==3600?"小時":"分鐘")+"分桶");
        }

        boolean matches(StructuredFeatureIntent i) {
            return i!=null && dims.equals(i.getDimensions()) && metric.equals(i.getMetricType())
                    && direction.equals(i.getFilterBizType()) && fx==i.isUseFxConversion()
                    && "amount".equals(i.getAmountField()) && "ROLLING".equals(i.getWindowType())
                    && Objects.equals(window.seconds(),i.getWindowSizeSeconds());
        }

        String question(String locale) {
            String conversion = fx ? msg(locale,"每筆折 USD","逐笔折 USD","取引ごとに USD 換算","convert each to USD")
                    : dims.contains("currency") ? msg(locale,"原幣分組","原币分组","原通貨別","by original currency") : "";
            return (direction.equals("DEPOSIT") ? msg(locale,"入金","入金","入金","Deposit") : msg(locale,"出金","出金","出金","Withdrawal"))
                    +" ("+direction+") · "+metric+(metric.equals("COUNT")?"(1)":"(amount)")+" · "+String.join(" × ",dims)
                    +(conversion.isEmpty()?"":" · "+conversion)+msg(locale," · 正金額，不限狀態。"," · 正金额，不限状态。",
                    " · 正の金額、全ステータス。"," · Positive amounts, all statuses. ")+window.explain(locale,true);
        }
    }
}
