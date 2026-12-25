package com.bdp.explorer.cluster;

import com.bdp.cluster.connectivity.HBaseConfigurationFactory;
import com.bdp.common.security.KeytabMaterializer;
import com.bdp.explorer.cluster.ExplorerClientCache.ClientLease;
import com.bdp.explorer.cluster.ExplorerClusterRegistry.ResolvedHBaseExplorerTarget;
import com.bdp.explorer.cluster.ExplorerClusterRegistry.ResolvedKafkaExplorerTarget;
import org.apache.hadoop.hbase.client.Connection;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.Duration;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;

class ExplorerClientCacheTest {

    @Test
    void keysKafkaClientsByClusterAndConfigVersionAndDrainsInFlightLeasesOnVersionRotation() {
        Map<String, Properties> capturedAdminProps = new ConcurrentHashMap<>();
        AtomicInteger v1Closes = new AtomicInteger();
        AtomicInteger v2Closes = new AtomicInteger();

        AdminClient adminV1 = Mockito.mock(AdminClient.class);
        Mockito.doAnswer(inv -> {
            v1Closes.incrementAndGet();
            return null;
        }).when(adminV1).close(any(Duration.class));

        AdminClient adminV2 = Mockito.mock(AdminClient.class);
        Mockito.doAnswer(inv -> {
            v2Closes.incrementAndGet();
            return null;
        }).when(adminV2).close(any(Duration.class));

        try (KeytabMaterializer materializer = new KeytabMaterializer();
             HBaseConfigurationFactory hbaseFactory = new HBaseConfigurationFactory(materializer)) {

            ExplorerClientCache cache = new ExplorerClientCache(
                    materializer,
                    hbaseFactory,
                    props -> {
                        String clientId = props.getProperty("client.id");
                        capturedAdminProps.put(clientId, props);
                        return clientId.endsWith("-v1") ? adminV1 : adminV2;
                    },
                    props -> {
                        @SuppressWarnings("unchecked")
                        KafkaProducer<byte[], byte[]> mockProd = Mockito.mock(KafkaProducer.class);
                        return mockProd;
                    }
            );

            KafkaClusterInfo infoV1 = new KafkaClusterInfo(
                    "kafka-prod-a", "Prod Kafka A", "10.0.1.10:9093", "cluster", 1L, 1L, 1, "ACTIVE", true);
            ResolvedKafkaExplorerTarget targetV1 = new ResolvedKafkaExplorerTarget(
                    infoV1,
                    Map.of(
                            "bootstrapServers", "10.0.1.10:9093",
                            "securityProtocol", "SASL_PLAINTEXT",
                            "saslMechanism", "SCRAM-SHA-256",
                            "saslUsername", "explorer_user"
                    ),
                    Map.of("saslPassword", "super-secret-v1")
            );

            // 1. Acquire v1 lease and verify SASL inline JAAS properties were built
            ClientLease<AdminClient> leaseV1 = cache.acquireKafkaAdminLease(targetV1);
            assertSame(adminV1, leaseV1.client());
            assertEquals("kafka-prod-a:1", leaseV1.cacheKey());
            assertEquals(1, cache.getAdminInFlightCount("kafka-prod-a", 1));

            Properties v1Props = capturedAdminProps.get("bdp-explorer-admin-kafka-prod-a-v1");
            assertNotNull(v1Props);
            assertEquals("SASL_PLAINTEXT", v1Props.getProperty("security.protocol"));
            assertEquals("SCRAM-SHA-256", v1Props.getProperty("sasl.mechanism"));
            assertTrue(v1Props.getProperty("sasl.jaas.config").contains("ScramLoginModule"));

            // 2. While v1 lease is STILL IN-FLIGHT, configVersion increments to v2
            KafkaClusterInfo infoV2 = new KafkaClusterInfo(
                    "kafka-prod-a", "Prod Kafka A", "10.0.1.20:9093", "cluster", 1L, 1L, 2, "ACTIVE", true);
            ResolvedKafkaExplorerTarget targetV2 = new ResolvedKafkaExplorerTarget(
                    infoV2,
                    Map.of(
                            "bootstrapServers", "10.0.1.20:9093",
                            "securityProtocol", "SASL_PLAINTEXT",
                            "saslMechanism", "SCRAM-SHA-256",
                            "saslUsername", "explorer_user"
                    ),
                    Map.of("saslPassword", "super-secret-v2")
            );

            try (ClientLease<AdminClient> leaseV2 = cache.acquireKafkaAdminLease(targetV2)) {
                assertSame(adminV2, leaseV2.client());
                assertEquals("kafka-prod-a:2", leaseV2.cacheKey());

                // CRITICAL DRAINING INVARIANT: v1 is marked draining, NOT closed yet while leaseV1 is in-flight!
                assertTrue(leaseV1.isDraining());
                assertTrue(cache.isAdminVersionAlive("kafka-prod-a", 1));
                assertEquals(1, cache.getAdminInFlightCount("kafka-prod-a", 1));
                assertEquals(0, v1Closes.get());
            }

            // 3. Once in-flight leaseV1 completes, v1 AdminClient closes immediately while v2 remains cached!
            leaseV1.close();
            assertEquals(1, v1Closes.get());
            assertFalse(cache.isAdminVersionAlive("kafka-prod-a", 1));
            assertTrue(cache.isAdminVersionAlive("kafka-prod-a", 2));
            assertEquals(0, v2Closes.get());

            // 4. Shutdown closes v2 cleanly
            cache.closeAll();
            assertEquals(1, v2Closes.get());
            assertFalse(cache.isAdminVersionAlive("kafka-prod-a", 2));
        }
    }

    @Test
    void delegatesHBaseOperationsThroughHBaseConfigurationFactoryLeaseAndSanitizesSecrets() {
        Connection mockHbaseConn = Mockito.mock(Connection.class);
        AtomicInteger openCount = new AtomicInteger();

        HBaseConfigurationFactory.UgiProvider stubUgi = new HBaseConfigurationFactory.UgiProvider() {
            @Override
            public HBaseConfigurationFactory.UgiHandle loginFromKeytab(
                    org.apache.hadoop.conf.Configuration conf, String principal, java.nio.file.Path keytabPath) {
                return createSimpleUser(principal);
            }

            @Override
            public HBaseConfigurationFactory.UgiHandle createSimpleUser(String username) {
                return new HBaseConfigurationFactory.UgiHandle() {
                    @Override
                    public String principal() {
                        return username;
                    }

                    @Override
                    public void checkTgtAndRelogin() {
                    }

                    @Override
                    public <T> T doAs(java.security.PrivilegedExceptionAction<T> action) throws java.io.IOException {
                        try {
                            return action.run();
                        } catch (java.io.IOException ioe) {
                            throw ioe;
                        } catch (Exception ex) {
                            throw new RuntimeException(ex);
                        }
                    }
                };
            }
        };

        try (KeytabMaterializer materializer = new KeytabMaterializer();
             HBaseConfigurationFactory hbaseFactory = new HBaseConfigurationFactory(
                     materializer,
                     stubUgi,
                     (conf, ugi) -> {
                         openCount.incrementAndGet();
                         return mockHbaseConn;
                     })) {

            ExplorerClientCache cache = new ExplorerClientCache(
                    materializer, hbaseFactory, AdminClient::create, KafkaProducer::new);

            HBaseClusterInfo info = new HBaseClusterInfo(
                    "hbase-c1", "HBase C1", "10.2.2.10", 2181, "cluster", 10L, 1L, 1, "ACTIVE", true);
            ResolvedHBaseExplorerTarget target = new ResolvedHBaseExplorerTarget(
                    info, Map.of("zkQuorum", "10.2.2.10", "zkPort", 2181), Map.of());

            String quorum = cache.executeHBase(target, (conn, conf) -> {
                assertSame(mockHbaseConn, conn);
                return conf.get("hbase.zookeeper.quorum");
            });
            assertEquals("10.2.2.10", quorum);
            assertEquals(1, openCount.get());
            assertTrue(hbaseFactory.isContextAlive("hbase-c1", 1));

            cache.evictHBase("hbase-c1");
            assertFalse(hbaseFactory.isContextAlive("hbase-c1", 1));

            String scrubbed = ExplorerClientCache.sanitizeSecrets(
                    "SASL login failed for password=my-raw-secret-token",
                    Map.of("saslPassword", "my-raw-secret-token")
            );
            assertFalse(scrubbed.contains("my-raw-secret-token"));
            assertTrue(scrubbed.contains("******"));
        }
    }
}
