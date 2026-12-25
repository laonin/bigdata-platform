package com.bdp.common.security;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * AES-256-GCM authenticated secret encryption & masking primitive.
 * <p>
 * Ciphertext format: {@code v1:<Base64(12-byte IV || ciphertext || 16-byte GCM auth tag)>}.
 * When {@code devMode == false}, a missing/blank master key or any key whose decoded size is not
 * 32 bytes fails fast with {@link IllegalStateException}.
 */
public class SecretCipher {
    public static final String CIPHERTEXT_PREFIX = "v1:";
    public static final String MASKED_VALUE = "******";

    private static final String AES_ALGORITHM = "AES";
    private static final String AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int KEY_LENGTH_BYTES = 32;
    private static final int GCM_IV_LENGTH_BYTES = 12;
    private static final int GCM_TAG_LENGTH_BITS = 128;
    private static final int GCM_TAG_LENGTH_BYTES = GCM_TAG_LENGTH_BITS / 8;
    private static final String LOCAL_DEV_SEED = "bdp-platform-local-dev-master-key-seed-v1";

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final TypeReference<LinkedHashMap<String, Object>> MAP_TYPE_REF =
            new TypeReference<>() {};

    private final SecretKeySpec secretKey;
    private final boolean devMode;
    private final SecureRandom secureRandom = new SecureRandom();

    public SecretCipher(String base64OrRawMasterKey, boolean devMode) {
        this.devMode = devMode;
        byte[] keyBytes = resolveMasterKeyBytes(base64OrRawMasterKey, devMode);
        this.secretKey = new SecretKeySpec(keyBytes, AES_ALGORITHM);
    }

    public boolean isDevMode() {
        return devMode;
    }

    public String encryptJsonMap(Map<String, Object> secretMap) {
        Map<String, Object> effective = secretMap == null ? Collections.emptyMap() : secretMap;
        try {
            String json = OBJECT_MAPPER.writeValueAsString(effective);
            return encryptString(json);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to serialize and encrypt secret map", ex);
        }
    }

    public Map<String, Object> decryptJsonMap(String ciphertext) {
        if (ciphertext == null || ciphertext.isBlank()) {
            return new LinkedHashMap<>();
        }
        String json = decryptString(ciphertext);
        try {
            LinkedHashMap<String, Object> parsed = OBJECT_MAPPER.readValue(json, MAP_TYPE_REF);
            return parsed == null ? new LinkedHashMap<>() : parsed;
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to parse decrypted secret JSON map", ex);
        }
    }

    public String encryptString(String plaintext) {
        if (plaintext == null) {
            throw new IllegalArgumentException("Plaintext must not be null");
        }
        try {
            byte[] iv = new byte[GCM_IV_LENGTH_BYTES];
            secureRandom.nextBytes(iv);

            Cipher cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, new GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv));
            byte[] cipherBytes = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));

            ByteBuffer buffer = ByteBuffer.allocate(iv.length + cipherBytes.length);
            buffer.put(iv);
            buffer.put(cipherBytes);
            return CIPHERTEXT_PREFIX + Base64.getEncoder().encodeToString(buffer.array());
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("AES-256-GCM encryption failed", ex);
        }
    }

    public String decryptString(String ciphertext) {
        if (ciphertext == null || !ciphertext.startsWith(CIPHERTEXT_PREFIX)) {
            throw new IllegalStateException("Unsupported or malformed secret ciphertext format (expected 'v1:' prefix)");
        }
        String encodedPayload = ciphertext.substring(CIPHERTEXT_PREFIX.length()).trim();
        final byte[] combined;
        try {
            combined = Base64.getDecoder().decode(encodedPayload);
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException("Invalid Base64 in secret ciphertext", ex);
        }

        if (combined.length < GCM_IV_LENGTH_BYTES + GCM_TAG_LENGTH_BYTES) {
            throw new IllegalStateException("Secret ciphertext payload is too short for AES-256-GCM");
        }

        try {
            Cipher cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION);
            GCMParameterSpec spec = new GCMParameterSpec(GCM_TAG_LENGTH_BITS, combined, 0, GCM_IV_LENGTH_BYTES);
            cipher.init(Cipher.DECRYPT_MODE, secretKey, spec);
            byte[] plainBytes = cipher.doFinal(
                    combined,
                    GCM_IV_LENGTH_BYTES,
                    combined.length - GCM_IV_LENGTH_BYTES
            );
            return new String(plainBytes, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("AES-256-GCM decryption failed (authentication tag mismatch or wrong key)", ex);
        }
    }

    /**
     * Returns a shallow copy where every non-null value is replaced with {@code "******"}.
     */
    public static Map<String, Object> maskSecretMap(Map<String, Object> secretMap) {
        if (secretMap == null || secretMap.isEmpty()) {
            return new LinkedHashMap<>();
        }
        Map<String, Object> masked = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : secretMap.entrySet()) {
            masked.put(entry.getKey(), entry.getValue() == null ? null : MASKED_VALUE);
        }
        return masked;
    }

    /**
     * Extracts the set of secret keys that currently hold non-empty secret values.
     */
    public static Set<String> extractSecretKeys(Map<String, Object> secretMap) {
        if (secretMap == null || secretMap.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> keys = new LinkedHashSet<>();
        for (Map.Entry<String, Object> entry : secretMap.entrySet()) {
            Object val = entry.getValue();
            if (isNonEmptySecretValue(val)) {
                keys.add(entry.getKey());
            }
        }
        return Collections.unmodifiableSet(keys);
    }

    /**
     * Merges an incoming public-API secret patch onto existing decrypted secrets:
     * <ul>
     *   <li>If {@code incomingPatch == null}, returns a copy of {@code existingPlain}.</li>
     *   <li>Entries equal to {@code "******"} preserve {@code existingPlain.get(key)}.</li>
     *   <li>Entries set to {@code null} or {@code ""} explicitly remove {@code key}.</li>
     *   <li>Any other value updates {@code key} to the new secret value.</li>
     * </ul>
     */
    public static Map<String, Object> mergeSecretPatch(Map<String, Object> existingPlain,
                                                       Map<String, Object> incomingPatch) {
        Map<String, Object> merged = new LinkedHashMap<>();
        if (existingPlain != null) {
            for (Map.Entry<String, Object> entry : existingPlain.entrySet()) {
                if (entry.getValue() != null) {
                    merged.put(entry.getKey(), entry.getValue());
                }
            }
        }
        if (incomingPatch == null) {
            return merged;
        }
        for (Map.Entry<String, Object> patchEntry : incomingPatch.entrySet()) {
            String key = patchEntry.getKey();
            Object val = patchEntry.getValue();
            if (MASKED_VALUE.equals(val)) {
                if (existingPlain != null && existingPlain.get(key) != null) {
                    merged.put(key, existingPlain.get(key));
                } else {
                    merged.remove(key);
                }
            } else if (val == null || (val instanceof String s && s.isEmpty())) {
                merged.remove(key);
            } else {
                merged.put(key, val);
            }
        }
        return merged;
    }

    private static boolean isNonEmptySecretValue(Object val) {
        if (val == null) {
            return false;
        }
        if (val instanceof String s) {
            return !s.isBlank();
        }
        if (val instanceof byte[] b) {
            return b.length > 0;
        }
        if (val instanceof Collection<?> c) {
            return !c.isEmpty();
        }
        if (val instanceof Map<?, ?> m) {
            return !m.isEmpty();
        }
        return true;
    }

    private static byte[] resolveMasterKeyBytes(String base64OrRawMasterKey, boolean devMode) {
        if (base64OrRawMasterKey == null || base64OrRawMasterKey.isBlank()) {
            if (!devMode) {
                throw new IllegalStateException(
                        "BDP_MASTER_KEY is required when bdp.security.dev-mode=false (must be 32 bytes raw or Base64)");
            }
            return deriveDeterministicDevKey();
        }

        String trimmed = base64OrRawMasterKey.trim();

        // 1. Prefer Base64 decoding when it decodes cleanly to exactly 32 bytes
        byte[] base64Candidate = tryDecodeBase64(trimmed);
        if (base64Candidate != null && base64Candidate.length == KEY_LENGTH_BYTES) {
            return base64Candidate;
        }

        // 2. Fallback to raw UTF-8 32-byte string
        byte[] rawBytes = trimmed.getBytes(StandardCharsets.UTF_8);
        if (rawBytes.length == KEY_LENGTH_BYTES) {
            return rawBytes;
        }

        throw new IllegalStateException(
                "Invalid BDP_MASTER_KEY length: expected 32 bytes (256-bit AES) after Base64 decoding or raw UTF-8");
    }

    private static byte[] tryDecodeBase64(String value) {
        try {
            if (value.indexOf('-') >= 0 || value.indexOf('_') >= 0) {
                return Base64.getUrlDecoder().decode(value);
            }
            return Base64.getDecoder().decode(value);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static byte[] deriveDeterministicDevKey() {
        try {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            return sha256.digest(LOCAL_DEV_SEED.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable in JDK", ex);
        }
    }
}
