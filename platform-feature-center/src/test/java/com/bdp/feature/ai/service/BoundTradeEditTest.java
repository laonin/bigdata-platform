package com.bdp.feature.ai.service;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class BoundTradeEditTest {
    @Test void onlyTheNamedTermCanChange() {
        for (String direction : List.of("DEPOSIT","WITHDRAW")) {
            for (String key : List.of("user_id","channel")) {
                for (String metric : List.of("MAX","MIN")) {
                    var old = new WindowReview.Terms(direction,metric,List.of(key),true,TradeWindow.read("63天"));
                    for (String phrase : List.of("時間範圍幫我改成最近11天，其他條件不變。","请把时间改为11天",
                            "期間改為近11天","帮我改成过去11天，保留其他设定","週期調整為11天即可")) {
                        var days=old.edit(UsdWithdrawalRule.compact(phrase));
                        assertEquals(new WindowReview.Terms(direction,metric,List.of(key),true,TradeWindow.read("11天")),days,phrase);
                    }
                    String oldLabel=metric.equals("MAX")?"最高":"最低";
                    for (String phrase : List.of("不用找單筆"+oldLabel+"，改算總金額就好。","指标改为总额",
                            "改成累計金額，其他口徑保留","帮我改算金额合计","改看總金額")) {
                        assertEquals(new WindowReview.Terms(direction,"SUM",List.of(key),true,old.window()),
                                old.edit(UsdWithdrawalRule.compact(phrase)),phrase);
                    }
                    for (String phrase : List.of("改算總額，排除失敗","不用找單筆"+oldLabel+"，改算總金額並只看成功",
                            "週期改為11天至15天","不改算總額","改算總額後折U","改成最近1 1天","改成7天並改成最低")) {
                        assertNull(old.edit(UsdWithdrawalRule.compact(phrase)),phrase);
                    }
                }
            }
        }
    }
}
