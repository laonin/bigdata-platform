package com.bdp.feature.ai.skill;

import com.bdp.feature.ai.config.AiProperties;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/**
 * Loads and exposes the versioned, traceable BDP Feature Development Skill contract
 * (rules, system prompt, supported capabilities, and structured JSON schema) from project resources.
 */
@Component
public class FeatureDevSkillRegistry {

    public record SkillDefinition(
            String skillId,
            String skillVersion,
            String contractVersion,
            String sha256Checksum,
            String description,
            List<String> supportedMetrics,
            List<String> supportedWindowTypes,
            List<String> supportedBizTypes,
            List<String> supportedTargetCurrencies,
            String systemPrompt,
            Map<String, Object> responseJsonSchema
    ) {
        public String qualifiedVersion() {
            return skillId + "@" + skillVersion;
        }
    }

    private final SkillDefinition activeSkill;

    public FeatureDevSkillRegistry(AiProperties properties,
                                   ResourceLoader resourceLoader,
                                   ObjectMapper objectMapper) {
        this.activeSkill = loadSkill(properties.getSkill().getResourcePath(), resourceLoader, objectMapper);
    }

    public SkillDefinition getActiveSkill() {
        return activeSkill;
    }

    @SuppressWarnings("unchecked")
    private SkillDefinition loadSkill(String resourcePath,
                                      ResourceLoader resourceLoader,
                                      ObjectMapper objectMapper) {
        try {
            Resource res = resourceLoader.getResource(resourcePath);
            byte[] rawBytes;
            try (InputStream is = res.getInputStream()) {
                rawBytes = is.readAllBytes();
            }
            String checksum = sha256Hex(rawBytes).substring(0, 16);
            Map<String, Object> parsed = objectMapper.readValue(
                    new String(rawBytes, StandardCharsets.UTF_8),
                    new TypeReference<>() {});

            String skillId = requiredStr(parsed, "skillId");
            String skillVersion = requiredStr(parsed, "skillVersion");
            String contractVersion = String.valueOf(parsed.getOrDefault("contractVersion", "v1"));
            String description = String.valueOf(parsed.getOrDefault("description", ""));
            String systemPrompt = requiredStr(parsed, "systemPrompt");
            List<String> metrics = toStringList(parsed.get("supportedMetrics"));
            List<String> windows = toStringList(parsed.get("supportedWindowTypes"));
            List<String> bizTypes = toStringList(parsed.get("supportedBizTypes"));
            List<String> currencies = toStringList(parsed.get("supportedTargetCurrencies"));
            if (currencies.isEmpty()) {
                currencies = List.of("USD");
            }
            Map<String, Object> schema = parsed.get("responseJsonSchema") instanceof Map<?, ?> m
                    ? (Map<String, Object>) m
                    : Collections.emptyMap();

            if (schema.isEmpty()) {
                throw new IllegalStateException("Skill resource is missing responseJsonSchema: " + resourcePath);
            }

            return new SkillDefinition(
                    skillId,
                    skillVersion,
                    contractVersion,
                    checksum,
                    description,
                    List.copyOf(metrics),
                    List.copyOf(windows),
                    List.copyOf(bizTypes),
                    List.copyOf(currencies),
                    systemPrompt,
                    Collections.unmodifiableMap(schema)
            );
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to load versioned feature-dev skill from " + resourcePath, ex);
        }
    }

    private String requiredStr(Map<String, Object> map, String key) {
        Object val = map.get(key);
        if (val == null || String.valueOf(val).isBlank()) {
            throw new IllegalStateException("Missing required skill field: " + key);
        }
        return String.valueOf(val).trim();
    }

    private List<String> toStringList(Object obj) {
        if (obj instanceof Collection<?> c) {
            return c.stream().map(String::valueOf).toList();
        }
        return List.of();
    }

    private String sha256Hex(byte[] bytes) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] hash = digest.digest(bytes);
        StringBuilder sb = new StringBuilder(hash.length * 2);
        for (byte b : hash) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }
}
