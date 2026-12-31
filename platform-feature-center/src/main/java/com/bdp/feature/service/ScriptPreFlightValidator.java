package com.bdp.feature.service;

import com.bdp.common.spi.script.ScriptValidationResult;
import com.bdp.common.spi.script.ScriptViolation;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import groovy.lang.GroovyClassLoader;
import org.codehaus.groovy.control.CompilationFailedException;
import org.codehaus.groovy.control.CompilerConfiguration;
import org.codehaus.groovy.control.MultipleCompilationErrorsException;
import org.codehaus.groovy.control.customizers.SecureASTCustomizer;
import org.codehaus.groovy.control.messages.Message;
import org.codehaus.groovy.control.messages.SyntaxErrorMessage;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Task 2.3: Pre-flight AST security sandbox & readability template validator for both Groovy and Python scripts.
 * Reports exact 1-based line numbers and rule codes for every security or readability violation.
 */
@Service
public class ScriptPreFlightValidator {

    private static final List<String> REQUIRED_GROOVY_DOCBLOCK_TAGS = List.of(
            "@FeatureCode", "@Dimensions", "@Window", "@Formula"
    );
    private static final List<String> REQUIRED_GROOVY_METHODS = List.of(
            "filter", "lookup", "extractMetric", "postCompute"
    );

    private static final Map<String, Pattern> FORBIDDEN_GROOVY_PATTERNS = new LinkedHashMap<>();
    static {
        FORBIDDEN_GROOVY_PATTERNS.put("SANDBOX_SYSTEM_EXIT", Pattern.compile("\\bSystem\\s*\\.\\s*exit\\b"));
        FORBIDDEN_GROOVY_PATTERNS.put("SANDBOX_RUNTIME_EXEC", Pattern.compile("\\bRuntime\\s*\\.\\s*getRuntime\\b|\\bProcessBuilder\\b"));
        FORBIDDEN_GROOVY_PATTERNS.put("SANDBOX_RAW_IO_NET", Pattern.compile("\\bjava\\.(io|net|nio\\.file)\\.|\\bnew\\s+(File|FileWriter|FileReader|Socket|ServerSocket|URL)\\b"));
        FORBIDDEN_GROOVY_PATTERNS.put("SANDBOX_UNMANAGED_HBASE_CONN", Pattern.compile("\\bConnectionFactory\\s*\\.\\s*createConnection\\b"));
        FORBIDDEN_GROOVY_PATTERNS.put("SANDBOX_REFLECTION_OR_EVAL", Pattern.compile("\\bClass\\s*\\.\\s*forName\\b|\\bEval\\s*\\.\\s*(me|x|xy|xyz)\\b|\\bjava\\.lang\\.reflect\\b"));
        FORBIDDEN_GROOVY_PATTERNS.put("PRECISION_FLOAT_FORBIDDEN", Pattern.compile("\\b(double|float)\\s+[a-zA-Z_]|\\b(Double|Float)\\s*\\.\\s*parse(Double|Float)\\b"));
    }

    private static final String PYTHON_AST_CHECKER = """
            import ast, json, re, sys
            source = sys.stdin.read()
            violations = []
            FORBIDDEN_IMPORTS = {"os", "subprocess", "shutil", "socket", "ctypes", "importlib", "pty"}
            FORBIDDEN_CALLS = {"eval", "exec", "__import__", "compile", "open"}
            FORBIDDEN_ATTR_CALLS = {"system", "popen", "Popen", "run", "call", "check_output", "unlink", "remove", "rmdir"}
            try:
                tree = ast.parse(source)
            except SyntaxError as e:
                violations.append({
                    "language": "PYTHON",
                    "ruleCode": "PYTHON_SYNTAX_ERROR",
                    "lineNumber": e.lineno or 1,
                    "message": "Python syntax error"
                })
                print(json.dumps(violations))
                sys.exit(0)

            has_config_header = False
            defined_funcs = set()
            for node in ast.walk(tree):
                if isinstance(node, ast.Import):
                    for alias in node.names:
                        root = alias.name.split('.')[0]
                        if root in FORBIDDEN_IMPORTS:
                            violations.append({
                                "language": "PYTHON",
                                "ruleCode": "SANDBOX_FORBIDDEN_IMPORT",
                                "lineNumber": getattr(node, "lineno", 1),
                                "message": f"Forbidden Python import: {alias.name}"
                            })
                elif isinstance(node, ast.ImportFrom):
                    root = (node.module or "").split('.')[0]
                    if root in FORBIDDEN_IMPORTS:
                        violations.append({
                            "language": "PYTHON",
                            "ruleCode": "SANDBOX_FORBIDDEN_IMPORT",
                            "lineNumber": getattr(node, "lineno", 1),
                            "message": f"Forbidden Python import-from: {node.module}"
                        })
                elif isinstance(node, ast.Call):
                    if isinstance(node.func, ast.Name) and node.func.id in FORBIDDEN_CALLS:
                        violations.append({
                            "language": "PYTHON",
                            "ruleCode": "SANDBOX_FORBIDDEN_CALL",
                            "lineNumber": getattr(node, "lineno", 1),
                            "message": f"Forbidden Python builtin call: {node.func.id}()"
                        })
                    elif isinstance(node.func, ast.Attribute) and node.func.attr in FORBIDDEN_ATTR_CALLS:
                        violations.append({
                            "language": "PYTHON",
                            "ruleCode": "SANDBOX_FORBIDDEN_CALL",
                            "lineNumber": getattr(node, "lineno", 1),
                            "message": f"Forbidden Python attribute call: .{node.func.attr}()"
                        })
                elif isinstance(node, ast.FunctionDef):
                    defined_funcs.add(node.name)
                elif isinstance(node, ast.Assign):
                    for t in node.targets:
                        if isinstance(t, ast.Name) and t.id == "CONFIG_HEADER":
                            has_config_header = True
                elif isinstance(node, ast.AnnAssign):
                    if isinstance(node.target, ast.Name) and node.target.id == "CONFIG_HEADER":
                        has_config_header = True

            if not has_config_header:
                violations.append({
                    "language": "PYTHON",
                    "ruleCode": "TEMPLATE_MISSING_CONFIG_HEADER",
                    "lineNumber": 1,
                    "message": "Missing required Stage 1 CONFIG_HEADER dictionary"
                })
            for fn in ("build_baseline_sql", "execute_and_write_target"):
                if fn not in defined_funcs:
                    violations.append({
                        "language": "PYTHON",
                        "ruleCode": "TEMPLATE_MISSING_FUNCTION",
                        "lineNumber": 1,
                        "message": f"Missing required Python template function: {fn}"
                    })
            for idx, line in enumerate(source.splitlines(), start=1):
                if re.search(r"SELECT\\s+\\*", line, re.IGNORECASE):
                    violations.append({
                        "language": "PYTHON",
                        "ruleCode": "SQL_SELECT_STAR_FORBIDDEN",
                        "lineNumber": idx,
                        "message": "SELECT * is forbidden in standardized Doris backfill SQL; list explicit column aliases"
                    })
            print(json.dumps(violations))
            """;

    private static final int VALIDATION_CACHE_MAX_ENTRIES = 256;

    private final ObjectMapper objectMapper;
    private final String pythonExecutable;
    private final Map<String, ScriptValidationResult> groovyValidationCache = createBoundedLruCache();
    private final Map<String, ScriptValidationResult> pythonValidationCache = createBoundedLruCache();

    public ScriptPreFlightValidator(
            ObjectMapper objectMapper,
            @Value("${bdp.python.executable:python3}") String pythonExecutable) {
        this.objectMapper = objectMapper;
        this.pythonExecutable = pythonExecutable;
    }

    private static Map<String, ScriptValidationResult> createBoundedLruCache() {
        return Collections.synchronizedMap(new LinkedHashMap<>(64, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, ScriptValidationResult> eldest) {
                return size() > VALIDATION_CACHE_MAX_ENTRIES;
            }
        });
    }

    private static ScriptValidationResult copyResult(ScriptValidationResult cached) {
        return cached.isValid()
                ? ScriptValidationResult.passed()
                : ScriptValidationResult.failed(new ArrayList<>(cached.getViolations()));
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 MessageDigest unavailable", ex);
        }
    }

    public ScriptValidationResult validateDualScripts(String groovyScript, String pythonScript) {
        List<ScriptViolation> all = new ArrayList<>();
        all.addAll(validateGroovy(groovyScript).getViolations());
        if (pythonScript != null && !pythonScript.isBlank()) {
            all.addAll(validatePython(pythonScript).getViolations());
        }
        return all.isEmpty() ? ScriptValidationResult.passed() : ScriptValidationResult.failed(all);
    }

    public ScriptValidationResult validateGroovy(String sourceCode) {
        List<ScriptViolation> violations = new ArrayList<>();
        if (sourceCode == null || sourceCode.isBlank()) {
            violations.add(new ScriptViolation("GROOVY", "EMPTY_SCRIPT", 1, "Groovy script must not be empty"));
            return ScriptValidationResult.failed(violations);
        }

        String cacheKey = sha256Hex(sourceCode);
        ScriptValidationResult cached = groovyValidationCache.get(cacheKey);
        if (cached != null) {
            return copyResult(cached);
        }

        // 1. Line-by-line forbidden security & precision pattern check with exact line numbers
        String[] lines = sourceCode.split("\\R", -1);
        for (int i = 0; i < lines.length; i++) {
            int lineNo = i + 1;
            String line = lines[i];
            String trimmed = line.trim();
            if (trimmed.startsWith("//") || trimmed.startsWith("*")) {
                continue;
            }
            for (Map.Entry<String, Pattern> entry : FORBIDDEN_GROOVY_PATTERNS.entrySet()) {
                if (entry.getValue().matcher(line).find()) {
                    violations.add(new ScriptViolation(
                            "GROOVY",
                            entry.getKey(),
                            lineNo,
                            "Rule " + entry.getKey() + " violated at line " + lineNo + ": " + trimmed
                    ));
                }
            }
        }

        // 2. Template standardization checks: Docblock tags, 4-stage methods, BigDecimal presence
        for (String tag : REQUIRED_GROOVY_DOCBLOCK_TAGS) {
            if (!sourceCode.contains(tag)) {
                violations.add(new ScriptViolation(
                        "GROOVY", "TEMPLATE_MISSING_DOCBLOCK", 1,
                        "Missing standardized header Docblock tag: " + tag));
            }
        }
        for (String method : REQUIRED_GROOVY_METHODS) {
            Pattern methodSig = Pattern.compile("\\b" + method + "\\s*\\(");
            if (!methodSig.matcher(sourceCode).find()) {
                violations.add(new ScriptViolation(
                        "GROOVY", "TEMPLATE_MISSING_STAGE", 1,
                        "Missing required 4-stage Groovy entry point method: " + method + "(...)"));
            }
        }
        if (!sourceCode.contains("BigDecimal")) {
            violations.add(new ScriptViolation(
                    "GROOVY", "PRECISION_BIGDECIMAL_REQUIRED", 1,
                    "Standardized Groovy feature script MUST use BigDecimal for numeric metrics"));
        }

        // 3. Real Groovy SecureASTCustomizer compilation sandbox check
        boolean transientError = false;
        CompilerConfiguration config = buildSecureGroovyConfig();
        try (GroovyClassLoader loader = new GroovyClassLoader(Thread.currentThread().getContextClassLoader(), config)) {
            loader.parseClass(sourceCode, "BdpFeaturePreflightCheck.groovy");
        } catch (MultipleCompilationErrorsException ex) {
            for (Object msgObj : ex.getErrorCollector().getErrors()) {
                if (msgObj instanceof SyntaxErrorMessage sem) {
                    int line = Math.max(1, sem.getCause().getLine());
                    String text = sem.getCause().getMessage();
                    String rule = text != null && text.contains("not allowed")
                            ? "SANDBOX_AST_BLOCKED" : "GROOVY_COMPILE_ERROR";
                    violations.add(new ScriptViolation("GROOVY", rule, line, "Groovy syntax or sandbox violation"));
                } else if (msgObj instanceof Message m) {
                    violations.add(new ScriptViolation("GROOVY", "GROOVY_COMPILE_ERROR", 1, "Groovy compilation failed"));
                }
            }
        } catch (CompilationFailedException ex) {
            violations.add(new ScriptViolation("GROOVY", "GROOVY_COMPILE_ERROR", 1, "Groovy validation failed"));
        } catch (Exception ex) {
            transientError = true;
            violations.add(new ScriptViolation("GROOVY", "GROOVY_VALIDATION_ERROR", 1, "Groovy validation failed"));
        }

        ScriptValidationResult result = violations.isEmpty()
                ? ScriptValidationResult.passed()
                : ScriptValidationResult.failed(violations);
        if (!transientError) {
            groovyValidationCache.put(cacheKey, copyResult(result));
        }
        return result;
    }

    public ScriptValidationResult validatePython(String sourceCode) {
        List<ScriptViolation> violations = new ArrayList<>();
        if (sourceCode == null || sourceCode.isBlank()) {
            violations.add(new ScriptViolation("PYTHON", "EMPTY_SCRIPT", 1, "Python script must not be empty"));
            return ScriptValidationResult.failed(violations);
        }

        String cacheKey = (pythonExecutable == null ? "" : pythonExecutable) + "\0" + sha256Hex(sourceCode);
        ScriptValidationResult cached = pythonValidationCache.get(cacheKey);
        if (cached != null) {
            return copyResult(cached);
        }

        boolean transientError = false;
        try {
            List<ScriptViolation> astViolations = runPythonAstChecker(sourceCode);
            violations.addAll(astViolations);
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
            transientError = true;
            violations.add(new ScriptViolation("PYTHON", "PYTHON_AST_UNAVAILABLE", 1, "Python AST validation unavailable"));
        }

        ScriptValidationResult result = violations.isEmpty()
                ? ScriptValidationResult.passed()
                : ScriptValidationResult.failed(violations);
        if (!transientError) {
            pythonValidationCache.put(cacheKey, copyResult(result));
        }
        return result;
    }

    private CompilerConfiguration buildSecureGroovyConfig() {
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

    private List<ScriptViolation> runPythonAstChecker(String sourceCode) throws Exception {
        String exe = resolvePythonExecutable();
        String encodedChecker = Base64.getEncoder()
                .encodeToString(PYTHON_AST_CHECKER.getBytes(StandardCharsets.UTF_8));
        String bootstrap = "import base64; exec(base64.b64decode('" + encodedChecker + "').decode('utf-8'))";
        ProcessBuilder pb = new ProcessBuilder(exe, "-c", bootstrap);
        return runAstProcess(pb, sourceCode, 10);
    }

    List<ScriptViolation> runAstProcess(ProcessBuilder pb, String sourceCode, int timeoutSeconds) throws Exception {
        var allowed = LocalDevSubprocessBackfillExecutor.childEnvironment(pb.environment(), null);
        allowed.remove("BDP_DORIS_PASSWORD");
        allowed.remove("BDP_MYSQL_CLI");
        pb.environment().clear();
        pb.environment().putAll(allowed);
        pb.redirectError(ProcessBuilder.Redirect.DISCARD);
        Process proc = pb.start();
        var streams = Executors.newFixedThreadPool(2, r -> {
            Thread thread = new Thread(r, "python-ast-stream");
            thread.setDaemon(true);
            return thread;
        });
        try {
            var output = streams.submit(() -> {
                try (var input = proc.getInputStream()) {
                    return input.readNBytes(1_048_577);
                }
            });
            var input = streams.submit(() -> {
                try (var stdin = proc.getOutputStream()) {
                    stdin.write(sourceCode.getBytes(StandardCharsets.UTF_8));
                }
                return null;
            });
            if (!proc.waitFor(timeoutSeconds, TimeUnit.SECONDS)) throw new IllegalStateException("Python AST checker timed out");
            if (proc.exitValue() != 0) throw new IllegalStateException("Python AST checker failed");
            input.get(1, TimeUnit.SECONDS);
            byte[] json = output.get(1, TimeUnit.SECONDS);
            if (json.length > 1_048_576) throw new IllegalStateException("Python AST response too large");
            return objectMapper.readValue(json, new TypeReference<>() {});
        } finally {
            if (proc.isAlive()) LocalDevSubprocessBackfillExecutor.kill(proc);
            streams.shutdownNow();
        }
    }

    private String resolvePythonExecutable() {
        return LocalDevSubprocessBackfillExecutor.resolveExecutable(pythonExecutable);
    }
}
