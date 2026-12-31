package com.bdp.feature.ai.service;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class BoundAmountEditTest {
    private static WindowReview.Terms terms(String side, String key, String op) {
        return new WindowReview.Terms(side,op,List.of(key),true,TradeWindow.read("63天"));
    }

    @Test void consumesEveryClauseAndChecksContext() {
        for (var side:List.of("DEPOSIT","WITHDRAW")) {
            for (var key:List.of("user_id","channel")) {
                var noun=key.equals("channel")?"每个渠道":"每个人";
                var max=terms(side,key,"MAX");
                for (var text:List.of("口径换一下，算"+noun+"的总额，不要最大值。",
                        "不再取最高金额，改算总额就行","其他都維持原樣，指標改用金額加總",
                        "改求總和，取消單筆最高","請幫我改看總金額，其他維度保留")) {
                    assertEquals(terms(side,key,"SUM"),max.edit(UsdWithdrawalRule.compact(text)),text);
                }
                for (var text:List.of("不用換算，保留原幣金額，並按"+key+"和原幣種共同分組。",
                        "请按"+noun+"与币种分别分组，不再换汇","取消折U，按原币别+"+key+"分开，其他不变")) {
                    var nativeTerms=new WindowReview.Terms(side,"MAX",List.of(key,"currency"),false,max.window());
                    assertEquals(nativeTerms,max.edit(UsdWithdrawalRule.compact(text)),text);
                    assertNull(nativeTerms.edit(UsdWithdrawalRule.compact(text)));
                    assertNull(terms(side,key,"COUNT").edit(UsdWithdrawalRule.compact(text)));
                }
            }
        }
    }

    @Test void rejectsPartialEditsAndContradictions() {
        var t=terms("DEPOSIT","user_id","MAX");
        for(var request:List.of("口径换一下，算每个人的总额，不要最大值","不用换算，按用户和币种分组")) {
            for(var extra:List.of("只看成功","取整","只算日元","原幣超過500","精確48小時","改為提款","僅渠道A","另加城市","去重")) {
                assertNull(t.edit(UsdWithdrawalRule.compact(request+"，"+extra)));
                assertNull(t.edit(UsdWithdrawalRule.compact(extra+"，"+request)));
            }
        }
        for(var bad:List.of("改算总额，改算最低","不用换算，改算总额","改算总额，不要最低值",
                "按渠道与原币分别分组，不换汇","不用換匯，按用戶和用戶和原幣分組","不用換匯，按用戶分組",
                "保留原幣金額","不用折U，按用戶和渠道和幣種分組","換算歐元，改算總額",
                "不用换算，按用户和币种分组，不用换算","本次不要改算总额","口径换一下，算每个人的总额，不要总额")) {
            assertNull(t.edit(UsdWithdrawalRule.compact(bad)),bad);
        }
    }
}
