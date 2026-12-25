package com.bdp.common.security;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

class KeytabMaterializerTest {

    @Test
    void concurrentLeasesShareMaterializedFileAndDeferredRetirementWaitsForInFlightLeases(@TempDir Path tempDir)
            throws Exception {
        Path secretsDir = tempDir.resolve("bdp-secrets");
        byte[] v1Bytes = "KRB5_KEYTAB_V1_BINARY_PAYLOAD".getBytes(StandardCharsets.UTF_8);
        byte[] v2Bytes = "KRB5_KEYTAB_V2_ROTATED_PAYLOAD".getBytes(StandardCharsets.UTF_8);

        try (KeytabMaterializer materializer = new KeytabMaterializer(secretsDir)) {
            KeytabMaterializer.Lease lease1a = materializer.acquire("hbase-prod-principal", 1, v1Bytes, ".keytab");
            KeytabMaterializer.Lease lease1b = materializer.acquire("hbase-prod-principal", 1, v1Bytes, "keytab");

            assertEquals(lease1a.getPath(), lease1b.getPath());
            assertEquals(2, materializer.activeRefCount("hbase-prod-principal", 1));
            assertArrayEquals(v1Bytes, Files.readAllBytes(lease1a.getPath()));

            // Verify restricted file permissions on POSIX or Windows NTFS
            PosixFileAttributeView posix = Files.getFileAttributeView(lease1a.getPath(), PosixFileAttributeView.class);
            if (posix != null) {
                assertEquals(
                        Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
                        posix.readAttributes().permissions()
                );
            } else {
                AclFileAttributeView acl = Files.getFileAttributeView(lease1a.getPath(), AclFileAttributeView.class);
                if (acl != null) {
                    assertEquals(1, acl.getAcl().size());
                    assertEquals(acl.getOwner(), acl.getAcl().get(0).principal());
                }
            }

            // Acquire v2 alongside active v1, then retire v1 while lease1a & lease1b are still in flight!
            KeytabMaterializer.Lease lease2 = materializer.acquire("hbase-prod-principal", 2, v2Bytes, ".keytab");
            assertNotEquals(lease1a.getPath(), lease2.getPath());

            materializer.retireVersion("hbase-prod-principal", 1);
            assertTrue(Files.exists(lease1a.getPath()), "Retired v1 file must remain alive while leases are open");
            assertArrayEquals(v1Bytes, Files.readAllBytes(lease1a.getPath()));

            // Close first v1 lease (idempotent double close must not drop refCount twice!)
            lease1a.close();
            lease1a.close();
            assertEquals(1, materializer.activeRefCount("hbase-prod-principal", 1));
            assertTrue(Files.exists(lease1b.getPath()), "Retired v1 file must remain until last lease closes");

            // Close final v1 lease -> file must be wiped and deleted immediately
            Path v1Path = lease1b.getPath();
            lease1b.close();
            assertEquals(0, materializer.activeRefCount("hbase-prod-principal", 1));
            assertFalse(Files.exists(v1Path), "Retired v1 file must be deleted once final lease closes");
            assertFalse(materializer.isVersionTracked("hbase-prod-principal", 1));

            // v2 remains untouched until retired
            assertTrue(Files.exists(lease2.getPath()));
            assertArrayEquals(v2Bytes, Files.readAllBytes(lease2.getPath()));
            Path v2Path = lease2.getPath();
            lease2.close();
            assertTrue(Files.exists(v2Path), "Unretired v2 file stays cached when refCount reaches 0");

            materializer.retireAllForKey("hbase-prod-principal");
            assertFalse(Files.exists(v2Path), "Retiring zero-refCount v2 deletes it immediately");
        }
    }

    @Test
    void multiThreadedAcquireAndCloseMaintainsExactReferenceCounts(@TempDir Path tempDir) throws Exception {
        byte[] payload = "CONCURRENT_KEYTAB_DATA_BYTES".getBytes(StandardCharsets.UTF_8);
        try (KeytabMaterializer materializer = new KeytabMaterializer(tempDir.resolve("bdp-secrets-mt"))) {
            ExecutorService pool = Executors.newFixedThreadPool(8);
            try {
                List<Callable<Path>> tasks = new ArrayList<>();
                for (int i = 0; i < 32; i++) {
                    tasks.add(() -> {
                        try (KeytabMaterializer.Lease lease =
                                     materializer.acquire("kafka-gssapi", 5, payload, ".keytab")) {
                            assertTrue(Files.exists(lease.getPath()));
                            assertEquals(payload.length, Files.size(lease.getPath()));
                            return lease.getPath();
                        }
                    });
                }
                List<Future<Path>> futures = pool.invokeAll(tasks);
                Path first = futures.get(0).get();
                for (Future<Path> f : futures) {
                    assertEquals(first, f.get());
                }
                assertEquals(0, materializer.activeRefCount("kafka-gssapi", 5));
                materializer.retireVersion("kafka-gssapi", 5);
                assertFalse(Files.exists(first));
            } finally {
                pool.shutdownNow();
            }
        }
    }
}
