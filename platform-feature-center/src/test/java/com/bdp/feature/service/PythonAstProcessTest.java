package com.bdp.feature.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.Duration;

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
}
