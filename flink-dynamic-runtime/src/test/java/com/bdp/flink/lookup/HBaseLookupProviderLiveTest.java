package com.bdp.flink.lookup;

import com.bdp.common.spi.lookup.DimensionLookupRegistry;
import org.apache.hadoop.hbase.TableName;
import org.apache.hadoop.hbase.client.*;
import org.apache.hadoop.hbase.util.Bytes;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Task 3.2 Live Integration Test against real WSL2 HBase 3.0.1 (ZK 127.0.0.1:2181):
 *   1. Creates a live HBase table `bdp_test_fx_rate` and seeds BTC/ETH exchange rates.
 *   2. Starts DimensionLookupRegistry + HBaseLookupProvider WITHOUT that table registered (returns empty).
 *   3. Hot-registers `bdp_test_fx_rate` dynamically without restarting the registry/provider.
 *   4. Verifies first lookup fetches from live HBase 3.0.1, second lookup hits Caffeine cache (remoteFetches stays 1),
 *      missing key hits short negative cache (anti-penetration), and registering a second table on the same ZK
 *      multiplexes onto ONE single cluster Connection!
 */
class HBaseLookupProviderLiveTest {

    @Test
    void hotLoadsNewHBaseTableAndServesCachedLookupsAgainstLiveHBase301() throws Exception {
        Assumptions.assumeTrue(isTcpReachable("127.0.0.1", 2181, 400),
                "Skipping live WSL2 HBase 3.0.1 test because 127.0.0.1:2181 is offline");
        String testTable1 = "bdp_it_fx_rate";
        String testTable2 = "bdp_it_user_tier";

        try (HBaseConnectionPool pool = new HBaseConnectionPool();
             HBaseLookupProvider provider = new HBaseLookupProvider(pool, false);
             DimensionLookupRegistry registry = new DimensionLookupRegistry()) {

            registry.registerProvider(provider);

            // Seed two real tables in live WSL2 HBase 3.0.1
            Connection adminConn = pool.getOrCreate("127.0.0.1", 2181, "/hbase", 5000);
            try (Admin admin = adminConn.getAdmin()) {
                ensureTable(admin, testTable1, "cf");
                ensureTable(admin, testTable2, "cf");
            }
            try (Table t1 = adminConn.getTable(TableName.valueOf(testTable1));
                 Table t2 = adminConn.getTable(TableName.valueOf(testTable2))) {
                Put btc = new Put(Bytes.toBytes("BTC"));
                btc.addColumn(Bytes.toBytes("cf"), Bytes.toBytes("rate_usd"), Bytes.toBytes("65000.50"));
                t1.put(btc);

                Put eth = new Put(Bytes.toBytes("ETH"));
                eth.addColumn(Bytes.toBytes("cf"), Bytes.toBytes("rate_usd"), Bytes.toBytes("3200.25"));
                t1.put(eth);

                Put vip = new Put(Bytes.toBytes("U1001"));
                vip.addColumn(Bytes.toBytes("cf"), Bytes.toBytes("tier"), Bytes.toBytes("VIP_GOLD"));
                t2.put(vip);
            }

            // Before hot-registration: lookup returns fallback without error
            assertFalse(provider.supportsTable("dim_fx_rate_live"));
            assertEquals(BigDecimal.ZERO,
                    registry.lookupHBaseDecimal("dim_fx_rate_live", "BTC", "rate_usd", BigDecimal.ZERO));

            // ZERO-RESTART HOT-LOAD of table 1!
            provider.registerOrUpdate(1001L, "dim_fx_rate_live", 1, Map.of(
                    "zkQuorum", "127.0.0.1",
                    "zkPort", 2181,
                    "tableName", testTable1,
                    "columnFamily", "cf",
                    "cacheTtlSeconds", 60,
                    "negativeCacheTtlSeconds", 15,
                    "lookupTimeoutMs", 4000
            ));
            assertTrue(provider.supportsTable("dim_fx_rate_live"));

            // 1st lookup -> remote fetch from live HBase 3.0.1
            BigDecimal btcRate1 = registry.lookupHBaseDecimal("dim_fx_rate_live", "BTC", "rate_usd", BigDecimal.ZERO);
            assertEquals(new BigDecimal("65000.50"), btcRate1);

            // 2nd & 3rd lookups -> served from Caffeine cache!
            BigDecimal btcRate2 = registry.lookupHBaseDecimal("dim_fx_rate_live", "BTC", "rate_usd", BigDecimal.ZERO);
            BigDecimal btcRate3 = registry.lookupHBaseDecimal("dim_fx_rate_live", "BTC", "rate_usd", BigDecimal.ZERO);
            assertEquals(new BigDecimal("65000.50"), btcRate2);
            assertEquals(new BigDecimal("65000.50"), btcRate3);

            HBaseLookupProvider.TableCacheStats stats1 = provider.getStats("dim_fx_rate_live").orElseThrow();
            assertEquals(1L, stats1.remoteFetches(), "Should fetch BTC from HBase exactly once");
            assertEquals(2L, stats1.cacheHits(), "Subsequent 2 lookups must hit Caffeine cache");

            // Anti-penetration negative cache check for missing currency
            assertEquals(BigDecimal.ZERO,
                    registry.lookupHBaseDecimal("dim_fx_rate_live", "NON_EXISTENT_COIN", "rate_usd", BigDecimal.ZERO));
            assertEquals(BigDecimal.ZERO,
                    registry.lookupHBaseDecimal("dim_fx_rate_live", "NON_EXISTENT_COIN", "rate_usd", BigDecimal.ZERO));

            HBaseLookupProvider.TableCacheStats statsAfterMiss = provider.getStats("dim_fx_rate_live").orElseThrow();
            assertEquals(2L, statsAfterMiss.remoteFetches(), "Missing key fetched once, second call served from negative cache");
            assertEquals(1L, statsAfterMiss.negativeHits(), "Negative cache must absorb repeated missing key");

            // Hot-load 2nd table on same cluster -> MUST multiplex onto the SAME 1 Connection
            provider.registerOrUpdate(1002L, "dim_user_tier_live", 1, Map.of(
                    "zkQuorum", "127.0.0.1",
                    "zkPort", 2181,
                    "tableName", testTable2,
                    "columnFamily", "cf",
                    "cacheTtlSeconds", 60,
                    "lookupTimeoutMs", 4000
            ));
            assertEquals("VIP_GOLD", registry.lookupHBaseString("dim_user_tier_live", "U1001", "tier", "STANDARD"));
            assertEquals(1, pool.activeConnectionCount(), "Two HBase tables on same ZK must share 1 Connection");

            // Cleanup test tables
            try (Admin admin = adminConn.getAdmin()) {
                dropIfExists(admin, testTable1);
                dropIfExists(admin, testTable2);
            }
        }
    }

    private void ensureTable(Admin admin, String name, String cf) throws Exception {
        TableName tn = TableName.valueOf(name);
        if (!admin.tableExists(tn)) {
            TableDescriptor desc = TableDescriptorBuilder.newBuilder(tn)
                    .setColumnFamily(ColumnFamilyDescriptorBuilder.of(cf))
                    .build();
            admin.createTable(desc);
        }
    }

    private void dropIfExists(Admin admin, String name) throws Exception {
        TableName tn = TableName.valueOf(name);
        if (admin.tableExists(tn)) {
            if (admin.isTableEnabled(tn)) {
                admin.disableTable(tn);
            }
            admin.deleteTable(tn);
        }
    }

    private static boolean isTcpReachable(String host, int port, int timeoutMs) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), timeoutMs);
            return true;
        } catch (Exception ex) {
            return false;
        }
    }
}
