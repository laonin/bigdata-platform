package com.bdp.server;

import com.bdp.common.spi.script.ScriptValidationResult;
import com.bdp.common.spi.script.ScriptViolation;
import com.bdp.feature.service.ScriptPreFlightValidator;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Task 2.3 verification: Groovy SecureASTCustomizer + Python AST pre-flight sandbox & template validator
 * blocking forbidden operations and reporting exact line numbers.
 */
@SpringBootTest
@ActiveProfiles("h2")
class ScriptPreFlightValidatorTest {

    @Autowired
    private ScriptPreFlightValidator validator;

    @Test
    void blocksSystemExitUnmanagedHBaseConnectionAndFloatArithmeticWithExactLines() {
        String maliciousGroovy = """
                /**
                 * @FeatureCode bad_feature
                 * @Dimensions [user_id]
                 * @Window LIFETIME
                 * @Formula test
                 */
                import com.bdp.common.spi.lookup.LookupContext
                import com.bdp.common.spi.script.EventRow
                import com.bdp.common.spi.script.WindowView
                import java.math.BigDecimal

                boolean filter(EventRow row) {
                    System.exit(1)
                    return true
                }
                Map<String, Object> lookup(EventRow row, LookupContext ctx) {
                    def conn = ConnectionFactory.createConnection()
                    return [:]
                }
                BigDecimal extractMetric(EventRow row, Map<String, Object> enriched) {
                    double badFloat = 12.34
                    return BigDecimal.valueOf(badFloat)
                }
                BigDecimal postCompute(WindowView window) {
                    return window.getStitchedSum()
                }
                """;

        ScriptValidationResult result = validator.validateGroovy(maliciousGroovy);
        assertFalse(result.isValid());

        ScriptViolation exitViolation = result.getViolations().stream()
                .filter(v -> "SANDBOX_SYSTEM_EXIT".equals(v.getRuleCode()))
                .findFirst().orElseThrow();
        assertEquals(13, exitViolation.getLineNumber());

        ScriptViolation hbaseViolation = result.getViolations().stream()
                .filter(v -> "SANDBOX_UNMANAGED_HBASE_CONN".equals(v.getRuleCode()))
                .findFirst().orElseThrow();
        assertEquals(17, hbaseViolation.getLineNumber());

        ScriptViolation floatViolation = result.getViolations().stream()
                .filter(v -> "PRECISION_FLOAT_FORBIDDEN".equals(v.getRuleCode()))
                .findFirst().orElseThrow();
        assertEquals(21, floatViolation.getLineNumber());
    }

    @Test
    void blocksUnsafePythonImportsCallsAndSelectStarWithExactLines() {
        String maliciousPython = """
                import os
                CONFIG_HEADER = {"feature_code": "bad_py"}

                def build_baseline_sql(cutoff_ts: int, dimensions=None) -> str:
                    os.system("rm -rf /")
                    return "SELECT * FROM bdp_dw.dwd_fin_ledger WHERE event_time <= 1"

                def execute_and_write_target(doris_cursor, cutoff_ts: int, dry_run: bool = False):
                    return {"status": "READY"}
                """;

        ScriptValidationResult result = validator.validatePython(maliciousPython);
        assertFalse(result.isValid());

        ScriptViolation importViolation = result.getViolations().stream()
                .filter(v -> "SANDBOX_FORBIDDEN_IMPORT".equals(v.getRuleCode()))
                .findFirst().orElseThrow();
        assertEquals(1, importViolation.getLineNumber());

        ScriptViolation callViolation = result.getViolations().stream()
                .filter(v -> "SANDBOX_FORBIDDEN_CALL".equals(v.getRuleCode()))
                .findFirst().orElseThrow();
        assertEquals(5, callViolation.getLineNumber());

        ScriptViolation selectStarViolation = result.getViolations().stream()
                .filter(v -> "SQL_SELECT_STAR_FORBIDDEN".equals(v.getRuleCode()))
                .findFirst().orElseThrow();
        assertEquals(6, selectStarViolation.getLineNumber());

        // Cached results must return defensive fresh copies so caller mutation cannot corrupt cached entries
        int originalSize = result.getViolations().size();
        result.getViolations().clear();
        ScriptValidationResult second = validator.validatePython(maliciousPython);
        assertFalse(second.isValid());
        assertEquals(originalSize, second.getViolations().size());
    }
}
