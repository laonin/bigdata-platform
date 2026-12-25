package com.bdp.common.security;

import org.junit.jupiter.api.Test;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class SecretCipherTest {

    @Test
    void nonDevModeFailsFastWhenKeyMissingOrWrongLength() {
        assertThrows(IllegalStateException.class, () -> new SecretCipher(null, false));
        assertThrows(IllegalStateException.class, () -> new SecretCipher("   ", false));

        String short16ByteBase64 = Base64.getEncoder().encodeToString(new byte[16]);
        assertThrows(IllegalStateException.class, () -> new SecretCipher(short16ByteBase64, false));
        assertThrows(IllegalStateException.class, () -> new SecretCipher("too-short-raw-key", false));
    }

    @Test
    void devModeDerivesDeterministicLocalKeyAcrossRestarts() {
        SecretCipher dev1 = new SecretCipher("", true);
        SecretCipher dev2 = new SecretCipher(null, true);
        assertTrue(dev1.isDevMode());

        String encrypted = dev1.encryptJsonMap(Map.of("password", "localDevSecret!"));
        assertTrue(encrypted.startsWith("v1:"));
        assertEquals("localDevSecret!", dev2.decryptJsonMap(encrypted).get("password"));
    }

    @Test
    void aes256GcmEncryptsWithFreshIvAndDetectsAnyTampering() {
        byte[] keyBytes = new byte[32];
        new SecureRandom().nextBytes(keyBytes);
        String base64Key = Base64.getEncoder().encodeToString(keyBytes);

        SecretCipher cipher = new SecretCipher(base64Key, false);
        assertFalse(cipher.isDevMode());

        Map<String, Object> secrets = Map.of(
                "saslPassword", "K@fka#S3cret!",
                "tokenVersion", 3
        );
        String c1 = cipher.encryptJsonMap(secrets);
        String c2 = cipher.encryptJsonMap(secrets);
        assertTrue(c1.startsWith("v1:"));
        assertNotEquals(c1, c2, "Random 12-byte GCM IV must yield distinct ciphertexts");

        Map<String, Object> decrypted = cipher.decryptJsonMap(c1);
        assertEquals("K@fka#S3cret!", decrypted.get("saslPassword"));
        assertEquals(3, decrypted.get("tokenVersion"));

        // Raw 32-byte ASCII master key also supported
        SecretCipher rawKeyCipher = new SecretCipher("0123456789abcdef0123456789abcdef", false);
        String rawEnc = rawKeyCipher.encryptJsonMap(Map.of("k", "v"));
        assertEquals("v", rawKeyCipher.decryptJsonMap(rawEnc).get("k"));

        // Wrong key rejected
        assertThrows(IllegalStateException.class, () -> rawKeyCipher.decryptJsonMap(c1));

        // Tamper 1 bit inside GCM payload/tag -> AEADBadTagException wrapped in IllegalStateException
        byte[] payload = Base64.getDecoder().decode(c1.substring("v1:".length()));
        payload[payload.length - 1] ^= 0x01;
        String tampered = "v1:" + Base64.getEncoder().encodeToString(payload);
        assertThrows(IllegalStateException.class, () -> cipher.decryptJsonMap(tampered));

        // Tamper 1 bit inside IV -> tag mismatch
        byte[] ivTamperedBytes = Base64.getDecoder().decode(c1.substring("v1:".length()));
        ivTamperedBytes[0] ^= 0x80;
        String ivTampered = "v1:" + Base64.getEncoder().encodeToString(ivTamperedBytes);
        assertThrows(IllegalStateException.class, () -> cipher.decryptJsonMap(ivTampered));

        // Missing v1: prefix rejected
        assertThrows(IllegalStateException.class, () -> cipher.decryptString("v2:AAAA"));
    }

    @Test
    void maskingKeyExtractionAndMergePatchPreserveMaskedAndDeleteClearedSecrets() {
        Map<String, Object> existing = new LinkedHashMap<>();
        existing.put("saslPassword", "orig-kafka-pw");
        existing.put("truststorePassword", "orig-ts-pw");
        existing.put("keytabBase64", "AAECAw==");

        Map<String, Object> masked = SecretCipher.maskSecretMap(existing);
        assertEquals(Map.of(
                "saslPassword", "******",
                "truststorePassword", "******",
                "keytabBase64", "******"
        ), masked);

        Set<String> keys = SecretCipher.extractSecretKeys(existing);
        assertEquals(Set.of("saslPassword", "truststorePassword", "keytabBase64"), keys);

        // Null incomingPatch preserves copy of existing
        assertEquals(existing, SecretCipher.mergeSecretPatch(existing, null));

        // Patch: preserve saslPassword ("******"), clear truststorePassword (""), update keytabBase64,
        // ignore bogus "******" on unknown key, clear another via explicit null
        Map<String, Object> incoming = new LinkedHashMap<>();
        incoming.put("saslPassword", "******");
        incoming.put("truststorePassword", "");
        incoming.put("keytabBase64", "NEW_KEYTAB_B64");
        incoming.put("neverExisted", "******");
        incoming.put("newToken", "tok-123");

        Map<String, Object> merged = SecretCipher.mergeSecretPatch(existing, incoming);
        assertEquals("orig-kafka-pw", merged.get("saslPassword"));
        assertFalse(merged.containsKey("truststorePassword"));
        assertEquals("NEW_KEYTAB_B64", merged.get("keytabBase64"));
        assertFalse(merged.containsKey("neverExisted"));
        assertEquals("tok-123", merged.get("newToken"));

        // Explicit null value also deletes key
        Map<String, Object> clearWithNull = new LinkedHashMap<>();
        clearWithNull.put("newToken", null);
        Map<String, Object> merged2 = SecretCipher.mergeSecretPatch(merged, clearWithNull);
        assertFalse(merged2.containsKey("newToken"));
        assertEquals("orig-kafka-pw", merged2.get("saslPassword"));
    }
}
