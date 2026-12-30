package com.bdp.offline.lineage;

import com.bdp.common.exception.BdpException;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class EditorSqlTest {
    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT 1", "  SELECT 'a;b' AS example;  \n", "-- sample\nselect count(*) from dw.orders where id > 3",
            "select a.id, b.name from orders a join users b on a.uid=b.id limit 10",
            "with src as (select id from orders) select * from src",
            "select region, sum(amount) from orders where id in (1, 2) group by region"
    })
    void reads(String script) {
        assertDoesNotThrow(() -> EditorSql.validate(script, false));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "INSERT INTO dst(id) VALUES (1)", "insert into dw.dst select id from dw.src",
            "insert into dw.dst(id, name) values (1, 'a'), (2, 'b')",
            "update orders set amount=2 where id=3", "DELETE FROM orders WHERE (id > 2 AND region='east')"
    })
    void writesNeedConfirmation(String script) {
        var denied = assertThrows(BdpException.class, () -> EditorSql.validate(script, false));
        assertEquals("WRITE_CONFIRMATION_REQUIRED", denied.getErrorCode());
        assertDoesNotThrow(() -> EditorSql.validate(script, true));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "", " -- no statement", "select 'unfinished", "select (", "select * from", "SELECT 1; DELETE FROM t",
            "drop table t", "create table t as select 1", "alter table t add age int", "truncate t", "show tables",
            "select unknown_udf(1)", "select custom.sum(1)", "select * from external_data('x')",
            "replace into t values (1)", "insert overwrite table t select 1", "select * into dst from src",
            "select 1 into outfile 'f'", "select load_file('f')", "select * from orders for update",
            "select 1 /*! INTO OUTFILE 'f' */", "select 1 /*M! INTO OUTFILE 'f' */", "select 1 --x; select 2",
            "select 1 -- x\r; select 2", "select '${bizdate}'", "select #{key}", "select '{{key}}'",
            "select * from t where id=?", "select :name", "select @user", "select 1; -- x\nupdate t set i=1",
            "update orders a join users b on a.uid=b.id set a.v=0 where b.id=1",
            "delete a from orders a join users b on a.uid=b.id where b.id=1"
    })
    void ambiguousEvenWhenConfirmed(String script) {
        var denied = assertThrows(BdpException.class, () -> EditorSql.validate(script, true));
        assertEquals("INVALID_EDITOR_SQL", denied.getErrorCode());
        assertNull(denied.getCause());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "update orders set note='where id=1'", "update orders set i=(select i from src where id=1)",
            "delete from orders -- where id=1", "delete from orders where 1=1", "delete from orders where true",
            "delete from orders where true=1", "update orders set v=3 where id=id",
            "delete from orders where id=1 or 1=1", "delete from orders where exists(select 1 from src where id=1)",
            "delete from orders", "update orders set amount=0"
    })
    void unrestrictedEvenWhenConfirmed(String script) {
        var denied = assertThrows(BdpException.class, () -> EditorSql.validate(script, true));
        assertEquals("WRITE_FILTER_REQUIRED", denied.getErrorCode());
        assertNull(denied.getCause());
    }
}
