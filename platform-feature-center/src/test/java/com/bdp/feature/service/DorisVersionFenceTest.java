package com.bdp.feature.service;

import com.bdp.common.exception.BdpException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DorisVersionFenceTest {
    @Test void concurrentDorisRowsetsRequireTheAuthoritativeSequenceColumn() {
        String unique = "ENGINE=OLAP UNIQUE KEY(`feature_code`, `composite_key`) ";
        String sequence = "PROPERTIES (\"function_column.sequence_col\" = \"feature_version\")";
        assertTrue(LiveFeatureStorageAccessor.verifyDorisTableDefinition(unique + sequence));
        assertFalse(LiveFeatureStorageAccessor.verifyDorisTableDefinition("ENGINE=InnoDB"));
        for (String ddl : new String[]{unique, unique + sequence.replace("feature_version", "updated_at"),
                unique + sequence.replace("feature_version", "feature_version2"),
                unique.replace("UNIQUE", "DUPLICATE") + sequence}) {
            var failure = assertThrows(BdpException.class, () -> LiveFeatureStorageAccessor.verifyDorisTableDefinition(ddl));
            assertEquals(409, failure.getHttpStatus());
            assertEquals("DORIS_VERSION_FENCE_REQUIRED", failure.getErrorCode());
        }
    }
}
