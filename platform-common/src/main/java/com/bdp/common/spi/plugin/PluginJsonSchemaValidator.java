package com.bdp.common.spi.plugin;

import com.bdp.common.exception.BdpException;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Lightweight pure-Java JSON Schema validator for component plugin {@code connectionSchema}
 * and {@code secretSchema} maps.
 */
public class PluginJsonSchemaValidator {

    public static List<String> validate(Map<String, Object> schema, Map<String, Object> config) {
        if (schema == null || schema.isEmpty()) {
            return List.of();
        }
        Map<String, Object> effectiveConfig = config == null ? Collections.emptyMap() : config;
        List<String> violations = new ArrayList<>();
        validateObjectSchema("", schema, effectiveConfig, violations);
        return Collections.unmodifiableList(violations);
    }

    public static void validateOrThrow(Map<String, Object> schema, Map<String, Object> config) {
        List<String> violations = validate(schema, config);
        if (!violations.isEmpty()) {
            throw new BdpException(
                    "PLUGIN_SCHEMA_VALIDATION_FAILED",
                    "Configuration failed plugin JSON Schema validation: " + String.join("; ", violations),
                    400,
                    violations
            );
        }
    }

    public static List<String> validateDescriptorConfigs(ComponentPluginDescriptor descriptor,
                                                         Map<String, Object> connectionConfig,
                                                         Map<String, Object> secretConfig) {
        Objects.requireNonNull(descriptor, "ComponentPluginDescriptor must not be null");
        List<String> violations = new ArrayList<>();
        for (String v : validate(descriptor.getConnectionSchema(), connectionConfig)) {
            violations.add("connectionConfig." + v);
        }
        for (String v : validate(descriptor.getSecretSchema(), secretConfig)) {
            violations.add("secretConfig." + v);
        }
        return Collections.unmodifiableList(violations);
    }

    public static void validateDescriptorConfigsOrThrow(ComponentPluginDescriptor descriptor,
                                                        Map<String, Object> connectionConfig,
                                                        Map<String, Object> secretConfig) {
        List<String> violations = validateDescriptorConfigs(descriptor, connectionConfig, secretConfig);
        if (!violations.isEmpty()) {
            throw new BdpException(
                    "PLUGIN_SCHEMA_VALIDATION_FAILED",
                    "Cluster configuration failed schema validation for " + descriptor.getTypeCode()
                            + ": " + String.join("; ", violations),
                    400,
                    violations
            );
        }
    }

    @SuppressWarnings("unchecked")
    private static void validateObjectSchema(String pathPrefix,
                                             Map<String, Object> schema,
                                             Map<String, Object> config,
                                             List<String> violations) {
        if (schema.get("allOf") instanceof Collection<?> branches) {
            for (Object branch : branches) {
                if (branch instanceof Map<?, ?> rule && rule.get("if") instanceof Map<?, ?> condition
                        && rule.get("then") instanceof Map<?, ?> consequent
                        && validate((Map<String, Object>) condition, config).isEmpty()) {
                    validateObjectSchema(pathPrefix, (Map<String, Object>) consequent, config, violations);
                }
            }
        }
        java.util.Set<String> failedRequiredKeys = new java.util.HashSet<>();
        Object requiredObj = schema.get("required");
        if (requiredObj instanceof Collection<?> requiredKeys) {
            for (Object reqKeyObj : requiredKeys) {
                if (reqKeyObj == null) {
                    continue;
                }
                String key = String.valueOf(reqKeyObj);
                String fieldPath = qualify(pathPrefix, key);
                if (!config.containsKey(key) || config.get(key) == null) {
                    violations.add("Missing required field '" + fieldPath + "'");
                    failedRequiredKeys.add(key);
                } else if (config.get(key) instanceof String s && s.isBlank()) {
                    violations.add("Required field '" + fieldPath + "' must not be blank");
                    failedRequiredKeys.add(key);
                }
            }
        }

        Map<String, Object> properties = Map.of();
        Object propsObj = schema.get("properties");
        if (propsObj instanceof Map<?, ?> rawProps) {
            properties = (Map<String, Object>) rawProps;
        }

        Object additionalProps = schema.get("additionalProperties");
        if (Boolean.FALSE.equals(additionalProps)) {
            for (String presentKey : config.keySet()) {
                if (!properties.containsKey(presentKey)) {
                    violations.add("Unknown property '" + qualify(pathPrefix, presentKey) + "' is not allowed");
                }
            }
        }

        for (Map.Entry<String, Object> propEntry : properties.entrySet()) {
            String key = propEntry.getKey();
            if (!config.containsKey(key) || failedRequiredKeys.contains(key)) {
                continue;
            }
            Object value = config.get(key);
            if (value == null) {
                continue;
            }
            if (!(propEntry.getValue() instanceof Map<?, ?> rawPropSchema)) {
                continue;
            }
            Map<String, Object> propSchema = (Map<String, Object>) rawPropSchema;
            validateValue(qualify(pathPrefix, key), propSchema, value, violations);
        }
    }

    @SuppressWarnings("unchecked")
    private static void validateValue(String fieldPath,
                                      Map<String, Object> propSchema,
                                      Object value,
                                      List<String> violations) {
        Object typeSpec = propSchema.get("type");
        if (typeSpec != null && !matchesTypeSpec(typeSpec, value)) {
            violations.add("Field '" + fieldPath + "' expected type '" + typeSpec
                    + "' but got " + value.getClass().getSimpleName());
            return;
        }

        Object enumObj = propSchema.get("enum");
        if (enumObj instanceof Collection<?> allowedValues) {
            if (!containsJsonEquivalent(allowedValues, value)) {
                violations.add("Field '" + fieldPath + "' must be one of " + allowedValues);
            }
        }

        if (value instanceof Number numberVal) {
            BigDecimal actual = toBigDecimal(numberVal);
            if (actual == null) {
                violations.add("Field '" + fieldPath + "' must be a finite number");
                return;
            }
            Object minObj = propSchema.get("minimum");
            if (minObj instanceof Number minNum) {
                BigDecimal min = toBigDecimal(minNum);
                if (min != null && actual.compareTo(min) < 0) {
                    violations.add("Field '" + fieldPath + "' must be >= " + minObj);
                }
            }
            Object maxObj = propSchema.get("maximum");
            if (maxObj instanceof Number maxNum) {
                BigDecimal max = toBigDecimal(maxNum);
                if (max != null && actual.compareTo(max) > 0) {
                    violations.add("Field '" + fieldPath + "' must be <= " + maxObj);
                }
            }
        }

        if (value instanceof String strVal) {
            Object minLenObj = propSchema.get("minLength");
            if (minLenObj instanceof Number minLen && strVal.length() < minLen.intValue()) {
                violations.add("Field '" + fieldPath + "' length must be >= " + minLen.intValue());
            }
            Object maxLenObj = propSchema.get("maxLength");
            if (maxLenObj instanceof Number maxLen && strVal.length() > maxLen.intValue()) {
                violations.add("Field '" + fieldPath + "' length must be <= " + maxLen.intValue());
            }
            Object patternObj = propSchema.get("pattern");
            if (patternObj instanceof String regex && !regex.isEmpty()) {
                try {
                    if (!Pattern.compile(regex).matcher(strVal).find()) {
                        violations.add("Field '" + fieldPath + "' does not match pattern '" + regex + "'");
                    }
                } catch (PatternSyntaxException ex) {
                    violations.add("Invalid schema regex pattern on '" + fieldPath + "': " + ex.getMessage());
                }
            }
        }

        if (value instanceof Collection<?> listVal) {
            Object itemsObj = propSchema.get("items");
            if (itemsObj instanceof Map<?, ?> rawItemSchema) {
                Map<String, Object> itemSchema = (Map<String, Object>) rawItemSchema;
                int idx = 0;
                for (Object item : listVal) {
                    if (item != null) {
                        validateValue(fieldPath + "[" + idx + "]", itemSchema, item, violations);
                    }
                    idx++;
                }
            }
        }

        if (value instanceof Map<?, ?> nestedMap) {
            validateObjectSchema(fieldPath, propSchema, (Map<String, Object>) nestedMap, violations);
        }
    }

    private static boolean matchesTypeSpec(Object typeSpec, Object value) {
        if (typeSpec instanceof String singleType) {
            return matchesSingleType(singleType, value);
        }
        if (typeSpec instanceof Collection<?> typeChoices) {
            for (Object choice : typeChoices) {
                if (choice instanceof String t && matchesSingleType(t, value)) {
                    return true;
                }
            }
            return false;
        }
        return true;
    }

    private static boolean matchesSingleType(String expectedType, Object value) {
        return switch (expectedType) {
            case "string" -> value instanceof String;
            case "integer" -> value instanceof Byte
                    || value instanceof Short
                    || value instanceof Integer
                    || value instanceof Long
                    || value instanceof BigInteger;
            case "number" -> value instanceof Number n && toBigDecimal(n) != null;
            case "boolean" -> value instanceof Boolean;
            case "array" -> value instanceof Collection<?> || value.getClass().isArray();
            case "object" -> value instanceof Map<?, ?>;
            case "null" -> value == null;
            default -> true;
        };
    }

    private static boolean containsJsonEquivalent(Collection<?> allowedValues, Object actual) {
        for (Object allowed : allowedValues) {
            if (Objects.equals(allowed, actual)) {
                return true;
            }
            if (allowed instanceof Number n1 && actual instanceof Number n2) {
                BigDecimal b1 = toBigDecimal(n1);
                BigDecimal b2 = toBigDecimal(n2);
                if (b1 != null && b2 != null && b1.compareTo(b2) == 0) {
                    return true;
                }
            }
        }
        return false;
    }

    private static BigDecimal toBigDecimal(Number number) {
        if (number instanceof BigDecimal bd) {
            return bd;
        }
        if (number instanceof BigInteger bi) {
            return new BigDecimal(bi);
        }
        if (number instanceof Byte || number instanceof Short || number instanceof Integer || number instanceof Long) {
            return BigDecimal.valueOf(number.longValue());
        }
        double d = number.doubleValue();
        if (Double.isNaN(d) || Double.isInfinite(d)) {
            return null;
        }
        return BigDecimal.valueOf(d);
    }

    private static String qualify(String prefix, String key) {
        return (prefix == null || prefix.isEmpty()) ? key : prefix + "." + key;
    }
}
