package com.bdp.feature.service;

import com.bdp.feature.dto.CoreLogicSummary;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DraftAggregationTest {
    private final CoreLogicSummary summary = new CoreLogicSummary();
    private final String guard = "CASE WHEN MAX(fx.rate_conflict) = 1 THEN NULL ELSE ";
    private final String live = "BigDecimal postCompute(WindowView window) { return window.getCurrentMax() }";

    DraftAggregationTest() {
        summary.setMetricType("MAX");
        summary.setFormulaDescription("MAX(amount)");
        summary.setWindowType("ROLLING");
    }

    private String baseline(String expr) {
        return "sql = f\"\"\"\n SELECT key, CAST(" + expr + " AS DECIMAL(38,8)) AS base_val, 0 AS delta FROM {source}\n\"\"\"";
    }

    @Test void commentsAndAuxiliaryAggregatesCannotOverrideTheProjection() {
        var r = DraftAggregation.inspect(summary,live,baseline(guard + " /* MAX(a) AS base_val */\n min (amount) END"));
        assertTrue(r.conflict());
        assertEquals("MIN",r.offline());
        assertFalse(r.canAlign());
        assertTrue(DraftAggregation.inspect(summary,live,baseline("SUM(amount)")).conflict());
        assertFalse(DraftAggregation.inspect(summary,live,baseline(guard + "MAX(amount) END")).conflict());
    }

    @Test void nullGuardDoesNotHideTheReturnedMinimum() {
        var r = DraftAggregation.inspect(summary,live.replace("return ", "return window.getCurrentMax() == null ? BigDecimal.ZERO : ")
                .replace(" : window.getCurrentMax()", " : window.getCurrentMin()"),baseline("MAX(amount)"));
        assertEquals("MIN",r.realtime());
        assertTrue(r.conflict());
    }

    @Test void unrecognisedCodeIsNotEvidenceForAnAutomaticChange() {
        var r = DraftAggregation.inspect(summary,"// "+live, "# "+baseline("MIN(amount)"));
        assertNull(r.realtime());
        assertNull(r.offline());
        assertFalse(r.canAlign());
        assertTrue(DraftAggregation.inspect(summary, live, baseline("MIN(amount)")).conflict());
        summary.setMetricType("DOD");
        assertNull(DraftAggregation.inspect(summary,live,baseline("SUM(amount)")));
    }
}
