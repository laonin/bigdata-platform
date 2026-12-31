package com.bdp.feature.ai.service;

import java.util.Objects;

public class WithdrawalCutoffTextTest {


    private static void check(String name, String expected, String actual) {
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError(name + " failed: expected=" + expected + ", actual=" + actual);
        }

    }

    @org.junit.jupiter.api.Test void checks() {
        check("null", null, WithdrawalCutoffText.forDetection(null));
        check("empty", "", WithdrawalCutoffText.forDetection(""));
        check("cn74", "提现 在最近74日的表现", WithdrawalCutoffText.forDetection("提现在最近74日的表现"));
        check("tw74", "提現 在最近74日的表現", WithdrawalCutoffText.forDetection("提現在最近74日的表現"));
        check("min1", "提现 在近1天情况", WithdrawalCutoffText.forDetection("提现在近1天情况"));
        check("max365", "提現 在過去365天的情況", WithdrawalCutoffText.forDetection("提現在過去365天的情況"));
        check("past7", "提现 在过去7日表现", WithdrawalCutoffText.forDetection("提现在过去7日表现"));
        String once = WithdrawalCutoffText.forDetection("提现在最近74日的表现");
        check("idempotent", once, WithdrawalCutoffText.forDetection(once));
        check("mixAfter", "提现在最近74日的表现，截至现在", WithdrawalCutoffText.forDetection("提现在最近74日的表现，截至现在"));
        check("mixBefore", "截至現在提現在最近30天情況", WithdrawalCutoffText.forDetection("截至現在提現在最近30天情況"));
        check("realNow", "現在提現", WithdrawalCutoffText.forDetection("現在提現"));
        check("realCutoff", "截至現在提現表現", WithdrawalCutoffText.forDetection("截至現在提現表現"));
        check("withdrawNow", "提现现在", WithdrawalCutoffText.forDetection("提现现在"));
        check("nowChange", "現在改提現", WithdrawalCutoffText.forDetection("現在改提現"));
        check("yesterday", "提現在昨天", WithdrawalCutoffText.forDetection("提現在昨天"));
        check("zeroDay", "提现在最近0日的表现", WithdrawalCutoffText.forDetection("提现在最近0日的表现"));
        check("over365", "提现在最近366日的表现", WithdrawalCutoffText.forDetection("提现在最近366日的表现"));
        check("otherNoun", "提现在最近74日的金额", WithdrawalCutoffText.forDetection("提现在最近74日的金额"));
        check("conflictRejected", "提现在最近74日的表现和最近30天的表现", WithdrawalCutoffText.forDetection("提现在最近74日的表现和最近30天的表现"));
        check("negationRejected", "不要提现在最近74日的表现", WithdrawalCutoffText.forDetection("不要提现在最近74日的表现"));
        org.junit.jupiter.api.Assertions.assertFalse(TradeScope.read("只统计提现在最近74日的表现").cutoff());
        org.junit.jupiter.api.Assertions.assertTrue(TradeScope.read("提现在最近74日的表现，截至现在").cutoff());
    }
}
