package com.bdp.cluster.connectivity;

import com.bdp.common.exception.BdpException;
import com.bdp.common.security.KeytabMaterializer;
import org.apache.hadoop.conf.Configuration;
import org.apache.hadoop.hbase.client.Connection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.PrivilegedExceptionAction;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class HBaseConfigurationFactoryTest {

    private static final ThreadLocal<String> ACTIVE_THREAD_PRINCIPAL = new ThreadLocal<>();

    @Test
    void dualKerberosPrincipalsExecuteConcurrentlyInCompleteIsolation(@TempDir Path tempDir) throws Exception {
        Map<String, AtomicInteger> reloginCounts = new ConcurrentHashMap<>();
        Map<String, Path> materializedKeytabPaths = new ConcurrentHashMap<>();

        HBaseConfigurationFactory.UgiProvider mockUgiProvider = new HBaseConfigurationFactory.UgiProvider() {
            @Override
            public HBaseConfigurationFactory.UgiHandle loginFromKeytab(Configuration conf,
                                                                       String principal,
                                                                       Path keytabPath) {
                assertEquals("kerberos", conf.get("hadoop.security.authentication"));
                assertEquals("kerberos", conf.get("hbase.security.authentication"));
                assertTrue(Files.isRegularFile(keytabPath), "Materialized keytab file must exist");
                materializedKeytabPaths.put(principal, keytabPath);
                reloginCounts.putIfAbsent(principal, new AtomicInteger());

                return new HBaseConfigurationFactory.UgiHandle() {
                    @Override
                    public String principal() {
                        return principal;
                    }

                    @Override
                    public void checkTgtAndRelogin() {
                        reloginCounts.get(principal).incrementAndGet();
                    }

                    @Override
                    public <T> T doAs(PrivilegedExceptionAction<T> action) {
                        String prev = ACTIVE_THREAD_PRINCIPAL.get();
                        ACTIVE_THREAD_PRINCIPAL.set(principal);
                        try {
                            return action.run();
                        } catch (RuntimeException re) {
                            throw re;
                        } catch (Exception ex) {
                            throw new RuntimeException(ex);
                        } finally {
                            if (prev == null) {
                                ACTIVE_THREAD_PRINCIPAL.remove();
                            } else {
                                ACTIVE_THREAD_PRINCIPAL.set(prev);
                            }
                        }
                    }
                };
            }

            @Override
            public HBaseConfigurationFactory.UgiHandle createSimpleUser(String username) {
                throw new UnsupportedOperationException("Expected Kerberos login");
            }
        };

        HBaseConfigurationFactory.ConnectionOpener mockOpener = (conf, ugi) -> createMockHBaseConnection(new AtomicBoolean(false));

        try (KeytabMaterializer materializer = new KeytabMaterializer(tempDir.resolve("secrets"));
             HBaseConfigurationFactory factory = new HBaseConfigurationFactory(materializer, mockUgiProvider, mockOpener)) {

            String sharedKrb5 = tempDir.resolve("krb5.conf").toString();
            HBaseConfigurationFactory.ClusterConnectionSpec aliceSpec = new HBaseConfigurationFactory.ClusterConnectionSpec(
                    "hbase-alice",
                    1,
                    Map.of(
                            "zkQuorum", "zk-a.bdp.local",
                            "zkPort", 2181,
                            "authMode", "KERBEROS",
                            "kerberosPrincipal", "alice@REALM",
                            "krb5ConfPath", sharedKrb5
                    ),
                    Map.of("keytabBase64", Base64.getEncoder().encodeToString("alice-keytab-bytes".getBytes(StandardCharsets.UTF_8)))
            );

            HBaseConfigurationFactory.ClusterConnectionSpec bobSpec = new HBaseConfigurationFactory.ClusterConnectionSpec(
                    "hbase-bob",
                    1,
                    Map.of(
                            "zkQuorum", "zk-b.bdp.local",
                            "zkPort", 2181,
                            "authMode", "KERBEROS",
                            "kerberosPrincipal", "bob@REALM",
                            "krb5ConfPath", sharedKrb5
                    ),
                    Map.of("keytabBase64", Base64.getEncoder().encodeToString("bob-keytab-bytes".getBytes(StandardCharsets.UTF_8)))
            );

            CyclicBarrier overlapBarrier = new CyclicBarrier(2);
            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                Future<String> aliceFuture = pool.submit(() -> factory.executeWithLease(aliceSpec, (conn, conf) -> {
                    assertEquals("alice@REALM", ACTIVE_THREAD_PRINCIPAL.get());
                    overlapBarrier.await(5, TimeUnit.SECONDS);
                    // Re-verify after barrier that Bob's concurrent login never overwrote Alice's UGI!
                    assertEquals("alice@REALM", ACTIVE_THREAD_PRINCIPAL.get());
                    assertEquals("zk-a.bdp.local", conf.get("hbase.zookeeper.quorum"));
                    return ACTIVE_THREAD_PRINCIPAL.get();
                }));

                Future<String> bobFuture = pool.submit(() -> factory.executeWithLease(bobSpec, (conn, conf) -> {
                    assertEquals("bob@REALM", ACTIVE_THREAD_PRINCIPAL.get());
                    overlapBarrier.await(5, TimeUnit.SECONDS);
                    assertEquals("bob@REALM", ACTIVE_THREAD_PRINCIPAL.get());
                    assertEquals("zk-b.bdp.local", conf.get("hbase.zookeeper.quorum"));
                    return ACTIVE_THREAD_PRINCIPAL.get();
                }));

                assertEquals("alice@REALM", aliceFuture.get(5, TimeUnit.SECONDS));
                assertEquals("bob@REALM", bobFuture.get(5, TimeUnit.SECONDS));
                assertTrue(reloginCounts.get("alice@REALM").get() >= 1);
                assertTrue(reloginCounts.get("bob@REALM").get() >= 1);
                assertNotEquals(
                        materializedKeytabPaths.get("alice@REALM"),
                        materializedKeytabPaths.get("bob@REALM"),
                        "Each cluster must materialize an isolated keytab file"
                );
            } finally {
                pool.shutdownNow();
            }
        }
    }

    @Test
    void configVersionRotationDrainsInFlightLeaseBeforeClosingConnectionOrDeletingKeytab(@TempDir Path tempDir) throws Exception {
        Map<Integer, AtomicBoolean> connectionClosedByVersion = new ConcurrentHashMap<>();
        AtomicReference<Path> v1KeytabPathRef = new AtomicReference<>();
        AtomicReference<Path> v2KeytabPathRef = new AtomicReference<>();

        HBaseConfigurationFactory.UgiProvider mockUgiProvider = new HBaseConfigurationFactory.UgiProvider() {
            @Override
            public HBaseConfigurationFactory.UgiHandle loginFromKeytab(Configuration conf, String principal, Path keytabPath) {
                if (keytabPath.getFileName().toString().contains("-v1-")) {
                    v1KeytabPathRef.set(keytabPath);
                } else {
                    v2KeytabPathRef.set(keytabPath);
                }
                return new HBaseConfigurationFactory.UgiHandle() {
                    @Override
                    public String principal() {
                        return principal;
                    }

                    @Override
                    public void checkTgtAndRelogin() {
                    }

                    @Override
                    public <T> T doAs(PrivilegedExceptionAction<T> action) {
                        try {
                            return action.run();
                        } catch (RuntimeException re) {
                            throw re;
                        } catch (Exception ex) {
                            throw new RuntimeException(ex);
                        }
                    }
                };
            }

            @Override
            public HBaseConfigurationFactory.UgiHandle createSimpleUser(String username) {
                throw new UnsupportedOperationException();
            }
        };

        AtomicInteger versionAllocationSeq = new AtomicInteger(0);
        HBaseConfigurationFactory.ConnectionOpener mockOpener = (conf, ugi) -> {
            int ver = versionAllocationSeq.incrementAndGet();
            AtomicBoolean closedFlag = new AtomicBoolean(false);
            connectionClosedByVersion.put(ver, closedFlag);
            return createMockHBaseConnection(closedFlag);
        };

        try (KeytabMaterializer materializer = new KeytabMaterializer(tempDir.resolve("rotation-secrets"));
             HBaseConfigurationFactory factory = new HBaseConfigurationFactory(materializer, mockUgiProvider, mockOpener)) {

            HBaseConfigurationFactory.ClusterConnectionSpec v1Spec = new HBaseConfigurationFactory.ClusterConnectionSpec(
                    "hbase-prod",
                    1,
                    Map.of("zkQuorum", "zk1.bdp.local", "authMode", "KERBEROS", "kerberosPrincipal", "hbase-svc@REALM"),
                    Map.of("keytabBase64", Base64.getEncoder().encodeToString("v1-keytab-secret".getBytes(StandardCharsets.UTF_8)))
            );
            HBaseConfigurationFactory.ClusterConnectionSpec v2Spec = new HBaseConfigurationFactory.ClusterConnectionSpec(
                    "hbase-prod",
                    2,
                    Map.of("zkQuorum", "zk1.bdp.local", "authMode", "KERBEROS", "kerberosPrincipal", "hbase-svc@REALM"),
                    Map.of("keytabBase64", Base64.getEncoder().encodeToString("v2-keytab-secret".getBytes(StandardCharsets.UTF_8)))
            );

            CountDownLatch v1InFlightEntered = new CountDownLatch(1);
            CountDownLatch allowV1ToFinish = new CountDownLatch(1);
            ExecutorService pool = Executors.newSingleThreadExecutor();
            try {
                Future<String> inFlightV1 = pool.submit(() -> factory.executeWithLease(v1Spec, (conn, conf) -> {
                    v1InFlightEntered.countDown();
                    assertTrue(allowV1ToFinish.await(5, TimeUnit.SECONDS));
                    // Inside the in-flight RPC, v1 connection and v1 keytab MUST still be alive!
                    assertFalse(conn.isClosed(), "v1 HBase Connection must NOT close while in-flight RPC holds lease");
                    assertTrue(Files.exists(v1KeytabPathRef.get()), "v1 keytab file must NOT be deleted while in-flight");
                    return "v1-completed";
                }));

                assertTrue(v1InFlightEntered.await(5, TimeUnit.SECONDS));
                assertEquals(1, factory.getInFlightCount("hbase-prod", 1));

                // Rotate to configVersion=2 while Thread 1 is still mid-flight on configVersion=1!
                String candidate = factory.executeProbe(v2Spec, (conn, conf) -> "candidate");
                assertEquals("candidate", candidate);
                assertTrue(connectionClosedByVersion.get(2).get());
                assertFalse(Files.exists(v2KeytabPathRef.get()));
                assertTrue(factory.isContextAlive("hbase-prod", 1));
                assertFalse(factory.isContextAlive("hbase-prod", 2));
                assertFalse(connectionClosedByVersion.get(1).get());

                String v2Result = factory.executeWithLease(v2Spec, (conn, conf) -> {
                    assertFalse(conn.isClosed());
                    return "v2-completed";
                });
                assertEquals("v2-completed", v2Result);

                // Verify v1 is draining (still alive because Thread 1 holds an active lease!)
                assertFalse(connectionClosedByVersion.get(1).get(), "v1 connection must remain open until v1 lease releases");
                assertTrue(Files.isRegularFile(v1KeytabPathRef.get()), "v1 keytab must remain intact until v1 lease releases");
                assertTrue(Files.isRegularFile(v2KeytabPathRef.get()), "v2 keytab must be materialized");

                // Now let Thread 1 finish its v1 RPC
                allowV1ToFinish.countDown();
                assertEquals("v1-completed", inFlightV1.get(5, TimeUnit.SECONDS));

                // Immediately upon v1 lease release, v1 connection is closed and v1 keytab is wiped & deleted!
                assertTrue(connectionClosedByVersion.get(1).get(), "v1 connection must close once last in-flight lease completes");
                assertFalse(Files.exists(v1KeytabPathRef.get()), "v1 keytab must be wiped & deleted once last lease completes");
                assertFalse(factory.isContextAlive("hbase-prod", 1));

                // Meanwhile v2 remains active and healthy!
                assertFalse(connectionClosedByVersion.get(3).get(), "v2 connection must stay open");
                assertTrue(Files.isRegularFile(v2KeytabPathRef.get()), "v2 keytab must remain intact");
                assertTrue(factory.isContextAlive("hbase-prod", 2));
            } finally {
                pool.shutdownNow();
            }
        }
    }

    @Test
    void rejectsConflictingJvmKrb5ConfPathWithHttp400(@TempDir Path tempDir) {
        HBaseConfigurationFactory.UgiProvider mockUgiProvider = new HBaseConfigurationFactory.UgiProvider() {
            @Override
            public HBaseConfigurationFactory.UgiHandle loginFromKeytab(Configuration conf, String principal, Path keytabPath) {
                return new HBaseConfigurationFactory.UgiHandle() {
                    @Override
                    public String principal() {
                        return principal;
                    }

                    @Override
                    public void checkTgtAndRelogin() {
                    }

                    @Override
                    public <T> T doAs(PrivilegedExceptionAction<T> action) throws IOExceptionWrapper {
                        try {
                            return action.run();
                        } catch (RuntimeException re) {
                            throw re;
                        } catch (Exception ex) {
                            throw new RuntimeException(ex);
                        }
                    }
                };
            }

            @Override
            public HBaseConfigurationFactory.UgiHandle createSimpleUser(String username) {
                throw new UnsupportedOperationException();
            }
        };

        try (KeytabMaterializer materializer = new KeytabMaterializer(tempDir.resolve("conflict-secrets"));
             HBaseConfigurationFactory factory = new HBaseConfigurationFactory(
                     materializer,
                     mockUgiProvider,
                     (conf, ugi) -> createMockHBaseConnection(new AtomicBoolean(false)))) {

            HBaseConfigurationFactory.ClusterConnectionSpec realmASpec = new HBaseConfigurationFactory.ClusterConnectionSpec(
                    "hbase-realm-a",
                    1,
                    Map.of(
                            "zkQuorum", "zk-a.bdp.local",
                            "authMode", "KERBEROS",
                            "kerberosPrincipal", "alice@REALM_A",
                            "krb5ConfPath", "/etc/krb5-realm-a.conf"
                    ),
                    Map.of("keytabBase64", Base64.getEncoder().encodeToString("keytab-a".getBytes(StandardCharsets.UTF_8)))
            );

            factory.executeWithLease(realmASpec, (conn, conf) -> "ok-a");

            HBaseConfigurationFactory.ClusterConnectionSpec conflictingRealmBSpec = new HBaseConfigurationFactory.ClusterConnectionSpec(
                    "hbase-realm-b",
                    1,
                    Map.of(
                            "zkQuorum", "zk-b.bdp.local",
                            "authMode", "KERBEROS",
                            "kerberosPrincipal", "bob@REALM_B",
                            "krb5ConfPath", "/etc/krb5-realm-b.conf"
                    ),
                    Map.of("keytabBase64", Base64.getEncoder().encodeToString("keytab-b".getBytes(StandardCharsets.UTF_8)))
            );

            BdpException ex = assertThrows(BdpException.class, () ->
                    factory.executeWithLease(conflictingRealmBSpec, (conn, conf) -> "should-fail"));
            assertEquals("HBASE_JVM_KRB5_CONFLICT", ex.getErrorCode());
            assertEquals(400, ex.getHttpStatus());
        }
    }

    private static final class IOExceptionWrapper extends java.io.IOException {
    }

    private static Connection createMockHBaseConnection(AtomicBoolean closedFlag) {
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(),
                new Class<?>[]{Connection.class},
                (proxy, method, args) -> {
                    if ("close".equals(method.getName())) {
                        closedFlag.set(true);
                        return null;
                    }
                    if ("isClosed".equals(method.getName())) {
                        return closedFlag.get();
                    }
                    if ("toString".equals(method.getName())) {
                        return "MockHBaseConnection[closed=" + closedFlag.get() + "]";
                    }
                    if ("hashCode".equals(method.getName())) {
                        return System.identityHashCode(proxy);
                    }
                    if ("equals".equals(method.getName())) {
                        return proxy == args[0];
                    }
                    return null;
                }
        );
    }
}
