package com.bdp.offline.lineage;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** 使用獨立計算的 UTF-8 向量固定跨語言序列化格式。 */
class TableIdTest {
    @Test
    void framingAndHashAreStable() {
        var id = new TableId("dev", "east", "庫", "sales");
        assertEquals("3:dev4:east3:庫5:sales", id.fqn());
        assertEquals("38d3a65a666a249c6a17c1445bef41071a34ada06c2c893f8e79ca1aee17e25c", id.hash());
    }

    @Test
    void boundariesAndScopeMatter() {
        var id = new TableId("dev", "east", "ab", "c");
        assertNotEquals(new TableId("dev", "east", "a", "bc").hash(), id.hash());
        assertNotEquals(new TableId("prod", "east", "ab", "c").hash(), id.hash());
        assertNotEquals(new TableId("dev", "west", "ab", "c").hash(), id.hash());
        assertNotEquals(new TableId("dev", "east", "AB", "c").hash(), id.hash());
        assertNotEquals(new TableId("dev", "east", "a:b", "c").hash(),
                new TableId("dev", "east", "a", "b:c").hash());
    }

    @Test
    void nullAndBlankPartsAreNeverWildcards() {
        assertThrows(IllegalArgumentException.class, () -> new TableId("dev", null, "a", "x"));
        assertThrows(IllegalArgumentException.class, () -> new TableId("dev", "east", " ", "x"));
        assertThrows(IllegalArgumentException.class, () -> new TableId("dev", "east", "a", "x\n"));
    }

    @Test
    void quotedIdentifiersAreUnescapedOnce() {
        var result = SqlLineage.parse("MYSQL_SQL", "SELECT * FROM `a.b`.`C``D`", "dev", "east", "wh");
        assertEquals(Set.of(new TableId("dev", "east", "a.b", "C`D")), result.inputs());
        assertEquals("AST", result.confidence());
    }

    @Test
    void snapshotRoundTrip() throws Exception {
        var parsed = SqlLineage.parse("DORIS_SQL", "INSERT INTO dst SELECT * FROM x", "dev", "east", "wh");
        ObjectMapper mapper = new ObjectMapper();
        assertEquals(parsed, mapper.readValue(mapper.writeValueAsBytes(parsed), SqlLineage.Result.class));
    }
}
