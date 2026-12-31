package com.bdp.feature.service;

import com.bdp.common.spi.script.ScriptViolation;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class PythonAstProcessTest {
    private final String python = System.getProperty("os.name").startsWith("Windows") ? "python" : "python3";
    private final ScriptPreFlightValidator validator = new ScriptPreFlightValidator(new ObjectMapper(), python);

    @Test void checkerClearsSecretsAndHandlesFullPipesInBothDirections() throws Exception {
        var builder = new ProcessBuilder(python, "-c", """
                import os, sys
                assert not any(name in os.environ for name in ('BDP_MASTER_KEY','BDP_DORIS_PASSWORD','BDP_MYSQL_CLI','PYTHONPATH'))
                sys.stdout.write(' ' * 200000)
                sys.stdout.flush()
                assert len(sys.stdin.read()) == 200000
                print('[]')
                """);
        for (var name : java.util.List.of("BDP_MASTER_KEY","BDP_DORIS_PASSWORD","BDP_MYSQL_CLI","PYTHONPATH"))
            builder.environment().put(name,"private-marker");
        assertTrue(validator.runAstProcess(builder,"x".repeat(200000),5).isEmpty());
    }

    @Test void hungCheckerTimesOutWithoutWaitingForEitherPipe() {
        var builder = new ProcessBuilder(python,"-c","import time; time.sleep(60)");
        assertTimeoutPreemptively(Duration.ofSeconds(6), () -> {
            var ex = assertThrows(IllegalStateException.class,
                    () -> validator.runAstProcess(builder,"x".repeat(200000),1));
            assertEquals("Python AST checker timed out",ex.getMessage());
        });
    }

    @Test void pythonValidationCacheReusesDeterministicResultsAndSkipsTransientFailures() {
        AtomicInteger calls = new AtomicInteger();
        var stubValidator = new ScriptPreFlightValidator(new ObjectMapper(), "stub-python") {
            @Override
            List<ScriptViolation> runAstProcess(ProcessBuilder pb, String sourceCode, int timeoutSeconds) throws Exception {
                int n = calls.incrementAndGet();
                if (n == 1) {
                    throw new IllegalStateException("transient startup failure");
                }
                if (sourceCode.contains("BAD")) {
                    return List.of(new ScriptViolation("PYTHON", "SANDBOX_FORBIDDEN_CALL", 1, "bad"));
                }
                return List.of();
            }
        };

        String validSource = "CONFIG_HEADER = {}\ndef build_baseline_sql(): pass\ndef execute_and_write_target(): pass\n";
        // First call throws transient error -> PYTHON_AST_UNAVAILABLE must NOT be cached
        var first = stubValidator.validatePython(validSource);
        assertFalse(first.isValid());
        assertEquals("PYTHON_AST_UNAVAILABLE", first.getViolations().get(0).getRuleCode());

        // Second call re-runs and succeeds, third call hits cache (no 3rd invocation)
        assertTrue(stubValidator.validatePython(validSource).isValid());
        assertTrue(stubValidator.validatePython(validSource).isValid());
        assertEquals(2, calls.get());

        // Deterministic violation is cached and returns defensive copy
        String badSource = "BAD_SCRIPT";
        var v1 = stubValidator.validatePython(badSource);
        assertFalse(v1.isValid());
        v1.getViolations().clear();
        var v2 = stubValidator.validatePython(badSource);
        assertFalse(v2.isValid());
        assertEquals(1, v2.getViolations().size());
        assertEquals(3, calls.get());
    }
}
