package com.bdp.flink.control;

import com.bdp.common.dto.flink.ResolvedStorageSpecDto;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Process-local comparison only. Capture the complete resolved client configuration, including
 * credentials and any datasource version exposed by the control plane. Never serialize this object.
 */
public final class StorageIdentity {
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    private final byte[] digest;

    public StorageIdentity(Object resolved) {
        try {
            byte[] encoded = MAPPER.writeValueAsBytes(resolved);
            try {
                digest = MessageDigest.getInstance("SHA-256").digest(encoded);
            } finally {
                Arrays.fill(encoded, (byte) 0);
            }
        } catch (IOException | NoSuchAlgorithmException | IllegalArgumentException invalid) {
            throw new IllegalArgumentException("Invalid storage configuration");
        }
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof StorageIdentity identity && MessageDigest.isEqual(digest, identity.digest);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(digest);
    }

    public static String columnFamily(ResolvedStorageSpecDto spec) {
        Object family = spec.getConnectionConfig().get("columnFamily");
        if (!(family instanceof String name) || name.isBlank() || name.contains(":")) {
            throw new IllegalArgumentException("HBase connectionConfig.columnFamily is required");
        }
        return name.trim();
    }
}
