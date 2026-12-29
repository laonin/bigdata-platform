package com.bdp.offline.lineage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.params.provider.Arguments.of;

/** 每個案例驗證完整輸入與輸出集合，防止別名誤報與巢狀漏報互相掩蓋。 */
class SqlLineageTest {
    static Stream<Arguments> cases() {
        return Stream.of(
                of("SELECT * FROM orders", "orders", "", "AST", "DORIS_SQL"),
                of("select a.id from orders a join customer b on a.id=b.id", "orders customer", "", "AST", "DORIS_SQL"),
                of("select * from (select * from (select * from t_inner) t2) t3", "t_inner", "", "AST", "DORIS_SQL"),
                of("WITH c AS (select * from x), d AS (select * from c join y on y.id=c.id) select * from d", "x y", "", "AST", "DORIS_SQL"),
                of("with x as (select * from raw.x) select * from x join other.x a on x.id=a.id", "raw.x other.x", "", "AST", "DORIS_SQL"),
                of("with x as (select * from x) select * from x", "x", "", "AST", "DORIS_SQL"),
                of("select * from (with x as (select * from y) select * from x) z join x on z.id=x.id", "x y", "", "AST", "DORIS_SQL"),
                of("WITH x AS (SELECT * FROM y) SELECT * FROM x UNION ALL SELECT * FROM x UNION SELECT * FROM z", "y z", "", "AST", "DORIS_SQL"),
                of("INSERT INTO ads.sales SELECT * FROM ods.sales", "ods.sales", "ads.sales", "AST", "DORIS_SQL"),
                of("INSERT OVERWRITE TABLE ads.day_sales SELECT * FROM ods.sales", "ods.sales", "ads.day_sales", "AST", "DORIS_SQL"),
                of("CREATE TABLE dwd.sales AS SELECT * FROM ods.sales", "ods.sales", "dwd.sales", "AST", "DORIS_SQL"),
                of("MERGE INTO mart t USING stage s ON (s.id=t.id) WHEN MATCHED THEN UPDATE SET t.v=s.v", "stage", "mart", "AST", "DORIS_SQL"),
                of("insert overwrite table ads.tx partition(dt='${bizdate}', hh) select * from ods.tx", "ods.tx", "ads.tx", "AST", "DORIS_SQL"),
                of("insert into x select * from y where d=${yyyyMMdd} and h='${hour}'", "y", "x", "AST", "DORIS_SQL"),
                of("/* insert into nope */ SELECT * FROM y -- JOIN x\n", "y", "", "AST", "DORIS_SQL"),
                of("SELECT 'from fake; select * from bogus' AS txt FROM a", "a", "", "AST", "DORIS_SQL"),
                of("insert into x select * from y;insert into z select * from x join d on d.a=x.a", "y d", "x z", "AST", "DORIS_SQL"),
                of("CREATE TEMPORARY TABLE tmp AS SELECT * FROM raw_src; insert into dst select * from tmp", "raw_src", "dst", "AST", "DORIS_SQL"),
                of("create table tmp as select * from x;insert into dst select * from tmp;drop table tmp", "x", "dst", "AST", "DORIS_SQL"),
                of("INSERT INTO result_table SELECT * FROM result_table WHERE dt='${Yesterday}'", "result_table", "result_table", "AST", "DORIS_SQL"),
                of("insert into t with label daily_agg select * from x", "x", "t", "AST", "DORIS_SQL"),
                of("REPLACE INTO agg SELECT * FROM raw_log", "raw_log", "agg", "AST", "DORIS_SQL"),
                of("SELECT * FROM `sales`.`order` o JOIN `history` h ON h.id=o.id", "sales.order history", "", "AST", "DORIS_SQL"),
                of("use raw; insert into mart.x select * from y; use ods; select * from z", "raw.y ods.z", "mart.x", "AST", "DORIS_SQL"),
                of("select * from x where exists (select 1 from y where y.id=x.id)", "x y", "", "AST", "DORIS_SQL"),
                of("select (select max(v) from stats) from a", "stats a", "", "AST", "DORIS_SQL"),
                of("with c as (select * from src) insert into dst select * from c", "src", "dst", "AST", "DORIS_SQL"),
                of("insert into dst with c as (select * from src) select * from c", "src", "dst", "AST", "DORIS_SQL"),
                of("SELECT * FROM", "", "", "UNKNOWN", "DORIS_SQL"),
                of("EXECUTE IMMEDIATE 'INSERT INTO x SELECT * FROM y'", "", "", "UNKNOWN", "DORIS_SQL"),
                of("select * from raw.t_${bizdate}", "", "", "UNKNOWN", "DORIS_SQL"),
                of("-- @input ods.raw\n-- @output mart.dst\nselect 1", "ods.raw", "mart.dst", "HINT", "DORIS_SQL"),
                of("/* @input ods.raw */ SELECT * FROM dim", "ods.raw dim", "", "HINT", "DORIS_SQL"),
                of("# @input ods.raw\n# @output mart.dst\nprint('select * from x')", "ods.raw", "mart.dst", "HINT", "PYTHON"),
                of("note = '''\n# @input fake\n'''\n# @input actual", "actual", "", "HINT", "PYTHON"),
                of("from src insert overwrite table dst1 select id insert into table dst2 select v", "src", "dst1 dst2", "LEXER_FALLBACK", "DORIS_SQL"),
                of("select * from a lateral view explode(a.arr) q as id", "a", "", "AST", "DORIS_SQL"),
                of("SELECT * FROM valid_table WHERE (", "valid_table", "", "LEXER_FALLBACK", "DORIS_SQL"),
                of("insert into a select * from b; execute immediate 'select * from c'", "b", "a", "LEXER_FALLBACK", "DORIS_SQL"),
                of("INSERT INTO x VALUES(1,'text; FROM bad')", "", "x", "AST", "DORIS_SQL"),
                of("select * from a where id in (select id from b union select id from c)", "a b c", "", "AST", "DORIS_SQL"),
                of("select * from x, y where x.id=y.id", "x y", "", "AST", "DORIS_SQL"),
                of("CREATE TABLE IF NOT EXISTS dst AS SELECT col FROM src", "src", "dst", "AST", "DORIS_SQL"),
                of("select * from a where note = 'John''s ; FROM nope'", "a", "", "AST", "DORIS_SQL"),
                of("select * from (select * from a union all select * from b) s join z on z.id=s.id", "a b z", "", "AST", "DORIS_SQL"),
                of("WITH RECURSIVE tree AS (SELECT * FROM root_table UNION ALL SELECT * FROM tree) SELECT * FROM tree", "root_table", "", "AST", "DORIS_SQL"),
                of("SELECT count(*) FROM `MixedCase`", "MixedCase", "", "AST", "DORIS_SQL"),
                of("select * from real_src where x=1; -- fake\nselect * from src2", "real_src src2", "", "AST", "DORIS_SQL"));
    }

    private static Set<TableId> ids(String names) {
        if (names.isBlank()) return Set.of();
        return Arrays.stream(names.split(" ")).map(name -> {
            int dot = name.indexOf('.');
            return new TableId("dev", "east", dot < 0 ? "wh" : name.substring(0, dot), name.substring(dot + 1));
        }).collect(Collectors.toSet());
    }

    @ParameterizedTest(name = "{index} {0}")
    @MethodSource("cases")
    void readAndWriteSets(String script, String inputs, String outputs, String confidence, String type) {
        var parsed = SqlLineage.parse(type, script, "dev", "east", "wh");
        assertAll(script,
                () -> assertEquals(ids(inputs), parsed.inputs()),
                () -> assertEquals(ids(outputs), parsed.outputs()),
                () -> assertEquals(confidence, parsed.confidence(), parsed.warnings().toString()),
                () -> assertEquals(Set.of("AST", "HINT").contains(confidence), parsed.warnings().isEmpty()));
    }

    @Test
    void unknownDefaultDoesNotPreventExplicitCoordinates() {
        var parsed = SqlLineage.parse("MYSQL_SQL", "select * from orders join ref.dim on 1=1", "dev", "east", "");
        assertEquals(ids("ref.dim"), parsed.inputs());
        assertFalse(parsed.warnings().isEmpty());
    }

    @Test
    void priorProductionIsInternalButSeparateEarlierReadsSurvive() {
        var parsed = SqlLineage.parse("HIVE_SQL", "select * from x;insert into x values(1);select * from x",
                "dev", "east", "wh");
        assertEquals(ids("x"), parsed.inputs());
        assertEquals(ids("x"), parsed.internal());
        assertEquals(ids("x"), parsed.outputs());
    }

    @Test
    void parserErrorsDoNotExposeScriptOrLiterals() {
        var parsed = SqlLineage.parse("STARROCKS_SQL", "SELECT 'confidential' FROM (", "dev", "east", "wh");
        assertFalse(parsed.warnings().isEmpty());
        assertFalse(parsed.toString().contains("confidential"));
    }

    @Test
    void oversizedQueriesAreRejectedBeforeAstConstruction() {
        assertThrows(IllegalArgumentException.class, () -> SqlLineage.parse("HIVE_SQL",
                "(".repeat(100) + "select 1", "dev", "east", "wh"));
    }
}
