package com.bdp.common.spi.script;

/**
 * SPI #4: Pluggable dynamic script engine adapter (Phase 1: Groovy 4.x sandbox; extensible to Aviator/JS/Python).
 */
public interface ScriptEngineAdapter {

    String engineType();

    ScriptValidationResult validate(String sourceCode);

    CompiledFeatureScript compile(String featureCode, int version, String sourceCode);
}
