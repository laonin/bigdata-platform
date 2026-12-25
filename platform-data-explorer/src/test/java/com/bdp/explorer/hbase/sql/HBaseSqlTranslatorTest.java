package com.bdp.explorer.hbase.sql;

import com.bdp.common.exception.BdpException;
import com.bdp.explorer.hbase.sql.HBaseQueryPlan.ColRef;
import com.bdp.explorer.hbase.sql.HBaseQueryPlan.FilterNode;
import com.bdp.explorer.hbase.sql.HBaseQueryPlan.OperationType;
import com.bdp.explorer.hbase.sql.HBaseQueryPlan.StatementType;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class HBaseSqlTranslatorTest {

    @Test
    void translatesSingleRowkeyGet() {
        HBaseQueryPlan plan = HBaseSqlTranslator.translate("SELECT * FROM dim_fx_rate WHERE rowkey = 'USD'", null);
        assertEquals(StatementType.SELECT, plan.statementType());
        assertEquals(OperationType.GET, plan.operationType());
        assertEquals("dim_fx_rate", plan.tableName());
        assertTrue(plan.selectAll());
        assertEquals(List.of("USD"), plan.exactRowkeys());
        assertEquals(HBaseSqlTranslator.DEFAULT_LIMIT, plan.limit());
    }

    @Test
    void translatesMultiGetWithIn() {
        HBaseQueryPlan plan = HBaseSqlTranslator.translate("SELECT rowkey, cf.usd_rate FROM dim_fx_rate WHERE rowkey IN ('USD', 'EUR', 'USD')", null);
        assertEquals(OperationType.MULTI_GET, plan.operationType());
        assertEquals(List.of("USD", "EUR"), plan.exactRowkeys());
        assertTrue(plan.selectRowkey());
        assertEquals(Set.of(new ColRef("cf", "usd_rate")), plan.fetchColumns());
    }

    @Test
    void translatesTrailingLikePrefixScan() {
        HBaseQueryPlan plan = HBaseSqlTranslator.translate("SELECT * FROM bdp_rt_feature_store WHERE rowkey LIKE 'user1%'", null);
        assertEquals(OperationType.PREFIX_SCAN, plan.operationType());
        assertEquals("user1", plan.rowPrefix());
        assertNull(plan.filter());
    }

    @Test
    void nonTrailingOrUnderscoreLikeFallsBackToResidualFilter() {
        HBaseQueryPlan mid = HBaseSqlTranslator.translate("SELECT * FROM dim_fx_rate WHERE rowkey LIKE '%USD%'", null);
        assertEquals(OperationType.FULL_SCAN, mid.operationType());
        assertNull(mid.rowPrefix());
        assertInstanceOf(FilterNode.Like.class, mid.filter());

        HBaseQueryPlan underscore = HBaseSqlTranslator.translate("SELECT * FROM bdp_rt_feature_store WHERE rowkey LIKE 'user_1%'", null);
        assertEquals(OperationType.FULL_SCAN, underscore.operationType());
        assertNull(underscore.rowPrefix());
        assertInstanceOf(FilterNode.Like.class, underscore.filter());
    }

    @Test
    void translatesRangeAndBoundaries() {
        HBaseQueryPlan plan = HBaseSqlTranslator.translate(
                "SELECT * FROM t WHERE rowkey > 'a' AND rowkey <= 'z'", null);
        assertEquals(OperationType.RANGE_SCAN, plan.operationType());
        assertEquals("a", plan.startRow());
        assertFalse(plan.startInclusive());
        assertEquals("z", plan.stopRow());
        assertTrue(plan.stopInclusive());
    }

    @Test
    void translatesBetweenRange() {
        HBaseQueryPlan plan = HBaseSqlTranslator.translate(
                "SELECT * FROM t WHERE rowkey BETWEEN 'k1' AND 'k9'", null);
        assertEquals(OperationType.RANGE_SCAN, plan.operationType());
        assertEquals("k1", plan.startRow());
        assertTrue(plan.startInclusive());
        assertEquals("k9", plan.stopRow());
        assertTrue(plan.stopInclusive());
    }

    @Test
    void widensProjectionForFilterColumns() {
        HBaseQueryPlan plan = HBaseSqlTranslator.translate(
                "SELECT rowkey, cf.usd_rate FROM dim_fx_rate WHERE cf.currency = 'USD'", null);
        assertFalse(plan.selectAll());
        assertEquals(2, plan.projectedColumns().size());
        // Fetch set must include both projected cf:usd_rate and filter-only cf:currency.
        assertEquals(Set.of(new ColRef("cf", "usd_rate"), new ColRef("cf", "currency")), plan.fetchColumns());
        assertNotNull(plan.filter());
    }

    @Test
    void preservesOrParenthesesAsFilterNode() {
        HBaseQueryPlan plan = HBaseSqlTranslator.translate(
                "SELECT * FROM dim_fx_rate WHERE (rowkey = 'USD' OR cf.code = 'EUR') AND cf.active = '1'", null);
        assertEquals(OperationType.FULL_SCAN, plan.operationType());
        assertInstanceOf(FilterNode.And.class, plan.filter());
        FilterNode.And and = (FilterNode.And) plan.filter();
        assertEquals(2, and.children().size());
        assertInstanceOf(FilterNode.Or.class, and.children().get(0));
    }

    @Test
    void supportsBacktickColonAndFamilyWildcardAndNamespaceDot() {
        HBaseQueryPlan plan = HBaseSqlTranslator.translate(
                "SELECT `cf:usd_rate`, cf.* FROM ns1.fx_table WHERE `cf:active` IS NOT NULL", null);
        assertEquals("ns1:fx_table", plan.tableName());
        assertEquals(Set.of("cf"), plan.projectedFamilies());
        assertEquals(1, plan.projectedColumns().size());
        assertEquals(new ColRef("cf", "usd_rate"), plan.projectedColumns().get(0).colRef());
        assertInstanceOf(FilterNode.IsNotNull.class, plan.filter());
    }

    @Test
    void supportsBacktickNamespaceTable() {
        HBaseQueryPlan plan = HBaseSqlTranslator.translate(
                "SELECT * FROM `myns:mytable` LIMIT 25", null);
        assertEquals("myns:mytable", plan.tableName());
        assertEquals(25, plan.limit());
        assertFalse(plan.limitCapped());
    }

    @Test
    void capsLimitAtMax() {
        HBaseQueryPlan plan = HBaseSqlTranslator.translate("SELECT * FROM dim_fx_rate LIMIT 5000", null);
        assertEquals(HBaseSqlTranslator.MAX_LIMIT, plan.limit());
        assertTrue(plan.limitCapped());
    }

    @Test
    void translatesCountStar() {
        HBaseQueryPlan plan = HBaseSqlTranslator.translate("SELECT COUNT(*) AS total FROM bdp_rt_feature_store", null);
        assertEquals(StatementType.COUNT, plan.statementType());
        assertEquals(OperationType.COUNT_SCAN, plan.operationType());
        assertEquals("total", plan.countAlias());
    }

    @Test
    void translatesShowTablesAndDescribe() {
        HBaseQueryPlan showAll = HBaseSqlTranslator.translate("SHOW TABLES;", null);
        assertEquals(StatementType.SHOW_TABLES, showAll.statementType());
        assertNull(showAll.namespaceFilter());

        HBaseQueryPlan showNs = HBaseSqlTranslator.translate("show tables in myns", null);
        assertEquals(StatementType.SHOW_TABLES, showNs.statementType());
        assertEquals("myns", showNs.namespaceFilter());

        HBaseQueryPlan desc = HBaseSqlTranslator.translate("DESCRIBE ns1.tbl;", null);
        assertEquals(StatementType.DESCRIBE, desc.statementType());
        assertEquals("ns1:tbl", desc.tableName());

        HBaseQueryPlan descShort = HBaseSqlTranslator.translate("DESC dim_fx_rate", null);
        assertEquals(StatementType.DESCRIBE, descShort.statementType());
        assertEquals("dim_fx_rate", descShort.tableName());
    }

    @Test
    void rejectsMutatingAndUnsupportedSql() {
        List<String> rejected = List.of(
                "DELETE FROM dim_fx_rate WHERE rowkey = 'USD'",
                "DROP TABLE dim_fx_rate",
                "INSERT INTO dim_fx_rate VALUES ('a')",
                "UPDATE dim_fx_rate SET cf.a = '1'",
                "SELECT * FROM a JOIN b ON a.rowkey = b.rowkey",
                "SELECT * FROM dim_fx_rate ORDER BY rowkey DESC",
                "SELECT * FROM dim_fx_rate GROUP BY cf.a",
                "SELECT * FROM dim_fx_rate WHERE cf.a IS NULL",
                "SELECT * FROM dim_fx_rate; DROP TABLE dim_fx_rate",
                "SELECT * FROM (SELECT * FROM dim_fx_rate) sub",
                "SELECT * FROM a UNION SELECT * FROM b"
        );
        for (String sql : rejected) {
            BdpException ex = assertThrows(BdpException.class, () -> HBaseSqlTranslator.translate(sql, null),
                    "Expected rejection for: " + sql);
            assertEquals("UNSUPPORTED_SQL", ex.getErrorCode(), "Wrong code for: " + sql);
            assertEquals(400, ex.getHttpStatus(), "Wrong HTTP status for: " + sql);
        }
    }
}
