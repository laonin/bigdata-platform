package com.bdp.feature.ai.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import org.junit.jupiter.api.Test;

class CjkDayEditTest {
    private static int days(String s) { return CjkDayEdit.days(UsdWithdrawalRule.compact(s)); }

    @Test void composesScopeActionAndRetention() {
        for (var length:new int[]{2,8,63,172,365}) {
            for (var action:new String[]{"幫我把時間窗口改用","请调整查询周期到","將統計窗口拉至","只要改看",
                    "把周期换成","請更新時間範圍至","時間範圍幫我改成","麻烦把统计区间改到"}) {
                for (var span:new String[]{"最近"+length+"天的資料","过去"+length+"日的数据","近"+length+"日"}) {
                    for (var form:new String[]{action+span,action+span+"，其他條件保持不變","其餘都照舊，"+action+span}) {
                        assertEquals(length,days(form),form);
                    }
                }
            }
        }
        assertEquals(20,days("单看近２０日的资料，其他不变"));
        assertEquals(52,days("其餘指標都保留，近52日就好"));
        assertEquals(16,days("保留其他設定，改看近16天"));
    }

    @Test void noPartialMatchOrImplicitChange() {
        for (var bad:new String[]{"1天","0天","001天","-15日","3 0天","3　0天","9.5天","366天","1000天",
                "24小時","48小时","5分鐘","12個交易日","17天半","3天或4天","7天到11天","7天且改為收入"}) {
            assertEquals(0,days("把時間窗口拉到最近"+bad),bad);
        }
        for (var extra:new String[]{"不","不要","不再","僅限美元","只要成功","剔除失敗","改為充值","精確","自然日",
                "按台北時間","且去重","改算總額","改用近12日","只看渠道","前一週","改原幣","閾值50","來源改成A"}) {
            for (var join:new String[]{"","，","。" }) {
                assertEquals(0,days(extra+join+"改看最近12天"),extra);
                assertEquals(0,days("改看最近12天"+join+extra),extra);
            }
        }
        for (var bad:new String[]{"拉","拉近20天","拉到近20天","拉新客戶最近12天","窗口拉近14天","只要單看近11天",
                "最近12天","其他不变，窗口拉到近12天，其他保留","看过去3天","改看近7天，改看近7天"}) {
            assertEquals(0,days(bad),bad);
        }
    }
}
