package com.bdp.explorer.hbase.sql;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class HBaseRowPredicateTest {
    private static HBaseQueryPlan plan(String select, String where) {
        return HBaseSqlTranslator.translate("SELECT " + select + " FROM orders WHERE " + where, null);
    }

    @Test
    void exactKeysIntersectAllOtherPredicatesInEitherOrder() {
        for (String select : List.of("*", "COUNT(*)")) {
            for (String where : List.of(
                    "rowkey IN ('a','p:01','p:02','z') AND rowkey LIKE 'p:%' AND rowkey > 'p:01'",
                    "'p:01' < rowkey AND rowkey LIKE 'p:%' AND rowkey IN ('a','p:01','p:02','z')",
                    "rowkey LIKE 'p:%' AND rowkey IN ('p:02','p:03') AND 'p:03' > rowkey")) {
                var plan = plan(select, where);
                assertFalse(plan.emptyResult(), where);
                assertEquals(List.of("p:02"), plan.exactRowkeys(), where);
            }
        }
    }

    @Test
    void emptyDoesNotMeanUnrestrictedForEitherProjection() {
        for (String where : List.of(
                "rowkey = 'a' AND rowkey = 'b'",
                "rowkey IN ('a','b') AND rowkey IN ('c','d')",
                "rowkey = 'p' AND rowkey > 'p'",
                "rowkey = 'a' AND rowkey LIKE 'p%'",
                "rowkey LIKE 'p%' AND rowkey LIKE 'z%' AND rowkey LIKE 'p:%'",
                "rowkey LIKE 'p%' AND rowkey >= 'q'",
                "rowkey >= 'b' AND rowkey < 'b'",
                "rowkey BETWEEN 'z' AND 'a'",
                "rowkey <= ''", "rowkey = ''")) {
            for (String select : List.of("*", "COUNT(*)")) {
                var plan = plan(select, where);
                assertTrue(plan.emptyResult(), where);
                assertTrue(plan.exactRowkeys().isEmpty(), where);
                assertEquals(true, plan.toSummaryMap().get("emptyResult"));
            }
        }
    }

    @Test
    void nestedPrefixesAndStrictBoundsAreOrderIndependent() {
        for (String where : List.of(
                "rowkey LIKE '城%' AND rowkey LIKE '城:%' AND rowkey > '城:1' AND rowkey >= '城:1'",
                "rowkey >= '城:1' AND '城:1' < rowkey AND rowkey LIKE '城:%' AND rowkey LIKE '城%'")) {
            var plan = plan("*", where);
            assertEquals("城:", plan.rowPrefix());
            assertFalse(plan.rowRange().contains("城:1"));
            assertTrue(plan.rowRange().contains("城:2"));
            assertFalse(plan.rowRange().contains("城外"));
        }
        var plan = plan("*", "rowkey >= '高' AND rowkey >= '😀' AND '😀' >= rowkey");
        assertEquals("😀", plan.startRow());
        assertTrue(plan.rowRange().contains("😀"));
    }

    @Test
    void orRemainsAResidualAndBackslashesAreLiteral() {
        var plan = plan("*", "rowkey IN ('a','b') AND (rowkey = 'a' OR rowkey LIKE 'z%')");
        assertEquals(List.of("a","b"), plan.exactRowkeys());
        assertInstanceOf(HBaseQueryPlan.FilterNode.Or.class, plan.filter());
        var literal = plan("*", "rowkey = 'sku:\\x00' AND rowkey LIKE 'sku:%'");
        assertEquals(List.of("sku:\\x00"), literal.exactRowkeys());
    }
}
