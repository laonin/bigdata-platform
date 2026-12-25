package com.bdp.flink.script;

import com.bdp.common.spi.lookup.LookupContext;
import com.bdp.common.spi.script.*;
import groovy.lang.GroovyClassLoader;
import groovy.lang.GroovySystem;
import groovy.lang.Script;
import org.codehaus.groovy.control.CompilationFailedException;
import org.codehaus.groovy.control.CompilerConfiguration;
import org.codehaus.groovy.control.MultipleCompilationErrorsException;
import org.codehaus.groovy.control.customizers.SecureASTCustomizer;
import org.codehaus.groovy.control.messages.Message;
import org.codehaus.groovy.control.messages.SyntaxErrorMessage;
import org.codehaus.groovy.runtime.InvokerHelper;

import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * Task 3.3: Versioned Groovy 4.x Sandbox ScriptEngineAdapter.
 *
 * Security & lifecycle invariants:
 *   - Enforces SecureASTCustomizer whitelist/blacklist matching Phase 2 ScriptPreFlightValidator identically.
 *   - Allocates one isolated GroovyClassLoader per compiled (featureCode, version).
 *   - Releasing/upgrading a version closes the old GroovyClassLoader and purges Groovy MetaClassRegistry entries
 *     to prevent Metaspace leaks during long-running zero-restart hot reloads.
 */
public class GroovySandboxEngine implements ScriptEngineAdapter {

    private static final Map<String, Pattern> FORBIDDEN_PATTERNS = new LinkedHashMap<>();
    static {
        FORBIDDEN_PATTERNS.put("SANDBOX_SYSTEM_EXIT", Pattern.compile("\\bSystem\\s*\\.\\s*exit\\b"));
        FORBIDDEN_PATTERNS.put("SANDBOX_RUNTIME_EXEC", Pattern.compile("\\bRuntime\\s*\\.\\s*getRuntime\\b|\\bProcessBuilder\\b"));
        FORBIDDEN_PATTERNS.put("SANDBOX_RAW_IO_NET", Pattern.compile("\\bjava\\.(io|net|nio\\.file)\\.|\\bnew\\s+(File|FileWriter|FileReader|Socket|ServerSocket|URL)\\b"));
        FORBIDDEN_PATTERNS.put("SANDBOX_UNMANAGED_HBASE_CONN", Pattern.compile("\\bConnectionFactory\\s*\\.\\s*createConnection\\b"));
        FORBIDDEN_PATTERNS.put("SANDBOX_REFLECTION_OR_EVAL", Pattern.compile("\\bClass\\s*\\.\\s*forName\\b|\\bEval\\s*\\.\\s*(me|x|xy|xyz)\\b|\\bjava\\.lang\\.reflect\\b"));
    }

    @Override
    public String engineType() {
        return "GROOVY";
    }

    @Override
    public ScriptValidationResult validate(String sourceCode) {
        List<ScriptViolation> violations = new ArrayList<>();
        if (sourceCode == null || sourceCode.isBlank()) {
            violations.add(new ScriptViolation("GROOVY", "EMPTY_SCRIPT", 1, "Groovy script must not be empty"));
            return ScriptValidationResult.failed(violations);
        }

        String[] lines = sourceCode.split("\\R", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            String trimmed = line.trim();
            if (trimmed.startsWith("//") || trimmed.startsWith("*")) {
                continue;
            }
            for (Map.Entry<String, Pattern> entry : FORBIDDEN_PATTERNS.entrySet()) {
                if (entry.getValue().matcher(line).find()) {
                    violations.add(new ScriptViolation("GROOVY", entry.getKey(), i + 1,
                            "Forbidden construct at line " + (i + 1) + ": " + trimmed));
                }
            }
        }

        CompilerConfiguration cfg = buildSecureConfig();
        try (GroovyClassLoader loader = new GroovyClassLoader(resolveParentClassLoader(), cfg)) {
            Class<?> clazz = loader.parseClass(sourceCode, "BdpSandboxValidate.groovy");
            GroovySystem.getMetaClassRegistry().removeMetaClass(clazz);
        } catch (MultipleCompilationErrorsException ex) {
            for (Object err : ex.getErrorCollector().getErrors()) {
                if (err instanceof SyntaxErrorMessage sem) {
                    int line = Math.max(1, sem.getCause().getLine());
                    violations.add(new ScriptViolation("GROOVY", "SANDBOX_AST_OR_SYNTAX", line, sem.getCause().getMessage()));
                } else if (err instanceof Message m) {
                    violations.add(new ScriptViolation("GROOVY", "GROOVY_COMPILE_ERROR", 1, m.toString()));
                }
            }
        } catch (CompilationFailedException ex) {
            violations.add(new ScriptViolation("GROOVY", "GROOVY_COMPILE_ERROR", 1, ex.getMessage()));
        } catch (Exception ex) {
            violations.add(new ScriptViolation("GROOVY", "GROOVY_VALIDATION_ERROR", 1, ex.getMessage()));
        }

        return violations.isEmpty() ? ScriptValidationResult.passed() : ScriptValidationResult.failed(violations);
    }

    @Override
    public CompiledFeatureScript compile(String featureCode, int version, String sourceCode) {
        ScriptValidationResult validation = validate(sourceCode);
        if (!validation.isValid()) {
            StringBuilder msg = new StringBuilder("Groovy sandbox rejected script for ")
                    .append(featureCode).append(" v").append(version).append(": ");
            for (ScriptViolation v : validation.getViolations()) {
                msg.append("[").append(v.getRuleCode()).append(" L").append(v.getLineNumber()).append("] ")
                        .append(v.getMessage()).append("; ");
            }
            throw new SecurityException(msg.toString());
        }

        CompilerConfiguration cfg = buildSecureConfig();
        GroovyClassLoader classLoader = new GroovyClassLoader(resolveParentClassLoader(), cfg);
        try {
            String safeName = (featureCode == null ? "feature" : featureCode.replaceAll("[^a-zA-Z0-9_]", "_"));
            String scriptName = "BdpFeature_" + safeName + "_v" + version + ".groovy";
            Class<?> scriptClass = classLoader.parseClass(sourceCode, scriptName);
            Script instance = (Script) scriptClass.getDeclaredConstructor().newInstance();
            return new GroovyCompiledFeatureScript(featureCode, version, classLoader, scriptClass, instance);
        } catch (Exception ex) {
            try {
                classLoader.close();
            } catch (Exception ignored) {
            }
            throw new IllegalStateException("Failed to compile Groovy feature " + featureCode + " v" + version + ": " + ex.getMessage(), ex);
        }
    }

    private CompilerConfiguration buildSecureConfig() {
        CompilerConfiguration config = new CompilerConfiguration();
        SecureASTCustomizer customizer = new SecureASTCustomizer();
        customizer.setClosuresAllowed(true);
        customizer.setMethodDefinitionAllowed(true);
        customizer.setPackageAllowed(false);
        customizer.setImportsWhitelist(List.of(
                "com.bdp.common.spi.lookup.LookupContext",
                "com.bdp.common.spi.script.EventRow",
                "com.bdp.common.spi.script.WindowView",
                "java.math.BigDecimal",
                "java.math.RoundingMode",
                "java.math.MathContext",
                "java.util.Map",
                "java.util.List",
                "java.util.Set",
                "java.util.LinkedHashMap",
                "java.util.HashMap",
                "java.util.ArrayList"
        ));
        customizer.setReceiversBlackList(List.of(
                System.class.getName(),
                Runtime.class.getName(),
                ProcessBuilder.class.getName(),
                Thread.class.getName(),
                "java.io.File",
                "java.net.URL",
                "java.net.Socket",
                "org.apache.hadoop.hbase.client.ConnectionFactory"
        ));
        config.addCompilationCustomizers(customizer);
        return config;
    }

    private ClassLoader resolveParentClassLoader() {
        ClassLoader cl = Thread.currentThread().getContextClassLoader();
        return cl != null ? cl : GroovySandboxEngine.class.getClassLoader();
    }

    /**
     * Compiled Groovy script wrapper with isolated GroovyClassLoader lifecycle and explicit unload support.
     */
    public static class GroovyCompiledFeatureScript implements CompiledFeatureScript {
        private final String featureCode;
        private final int version;
        private final GroovyClassLoader classLoader;
        private final Class<?> scriptClass;
        private final Script scriptInstance;
        private final AtomicBoolean closed = new AtomicBoolean(false);

        GroovyCompiledFeatureScript(String featureCode,
                                    int version,
                                    GroovyClassLoader classLoader,
                                    Class<?> scriptClass,
                                    Script scriptInstance) {
            this.featureCode = featureCode;
            this.version = version;
            this.classLoader = classLoader;
            this.scriptClass = scriptClass;
            this.scriptInstance = scriptInstance;
        }

        @Override
        public String getFeatureCode() {
            return featureCode;
        }

        @Override
        public int getVersion() {
            return version;
        }

        public boolean isClosed() {
            return closed.get();
        }

        public GroovyClassLoader getClassLoader() {
            return classLoader;
        }

        @Override
        public boolean filter(EventRow row) {
            ensureOpen();
            Object res = scriptInstance.invokeMethod("filter", new Object[]{row});
            return Boolean.TRUE.equals(res);
        }

        @Override
        @SuppressWarnings("unchecked")
        public Map<String, Object> lookup(EventRow row, LookupContext ctx) {
            ensureOpen();
            Object res = scriptInstance.invokeMethod("lookup", new Object[]{row, ctx});
            if (res instanceof Map<?, ?> m) {
                return (Map<String, Object>) m;
            }
            return Collections.emptyMap();
        }

        @Override
        public BigDecimal extractMetric(EventRow row, Map<String, Object> enriched) {
            ensureOpen();
            Object res = scriptInstance.invokeMethod("extractMetric", new Object[]{row, enriched});
            return toBigDecimal(res);
        }

        @Override
        public BigDecimal postCompute(WindowView window) {
            ensureOpen();
            Object res = scriptInstance.invokeMethod("postCompute", new Object[]{window});
            return toBigDecimal(res);
        }

        @Override
        public void close() {
            if (closed.compareAndSet(false, true)) {
                try {
                    InvokerHelper.removeClass(scriptClass);
                    GroovySystem.getMetaClassRegistry().removeMetaClass(scriptClass);
                    classLoader.clearCache();
                    classLoader.close();
                } catch (Exception ignored) {
                }
            }
        }

        private void ensureOpen() {
            if (closed.get()) {
                throw new IllegalStateException("CompiledFeatureScript already closed/unloaded: " + featureCode + " v" + version);
            }
        }

        private static BigDecimal toBigDecimal(Object val) {
            if (val == null) {
                return BigDecimal.ZERO;
            }
            if (val instanceof BigDecimal bd) {
                return bd;
            }
            return new BigDecimal(String.valueOf(val).trim());
        }
    }
}
