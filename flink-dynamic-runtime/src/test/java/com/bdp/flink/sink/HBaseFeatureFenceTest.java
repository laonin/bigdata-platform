package com.bdp.flink.sink;

import com.bdp.common.domain.BaselineNamespace;
import com.bdp.common.spi.storage.FeatureOutputRecord;
import com.bdp.flink.lookup.HBaseConnectionPool;
import org.apache.hadoop.hbase.Cell;
import org.apache.hadoop.hbase.CellUtil;
import org.apache.hadoop.hbase.client.*;
import org.apache.hadoop.hbase.util.Bytes;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

class HBaseFeatureFenceTest {
    private static final String CODE = "probeE";
    private static final String ROW = "probeE|user7";
    private static final String FENCE = "probeE|" + BaselineNamespace.SENTINEL_KEY;
    private static final byte[] CF = Bytes.toBytes("info");
    private static final byte[] VERSION = Bytes.toBytes("feature_version");
    private final Store store = new Store();

    private HBaseFeatureSink sink() {
        var sink = new HBaseFeatureSink(store, false);
        sink.open(Map.of("zkQuorum", "fixture.invalid", "columnFamily", "info", "tableName", "orders"));
        return sink;
    }

    private static FeatureOutputRecord value(int version, int amount) {
        var record = new FeatureOutputRecord();
        record.setFeatureVersion(version);
        record.setFeatureCode(CODE);
        record.setCompositeKey("user7");
        record.setFinalVal(BigDecimal.valueOf(amount));
        return record;
    }

    @Test void delayedOldBufferCannotReplaceCurrentVersion() {
        store.fence(2);
        var old = sink();
        var fresh = sink();
        old.writeFeature(value(1, 15));
        fresh.writeFeature(value(2, 90));
        fresh.flush();
        old.flush();
        assertRow(2, 90);
    }

    @Test void sameVersionMayUpdateAndNumericVersionTenSupersedesNine() {
        var sink = sink();
        for (int v : List.of(9, 10)) {
            sink.writeFeature(value(v, 1));
            sink.writeFeature(value(v, 2));
            sink.flush();
            assertRow(v, 2);
        }
        sink.writeFeature(value(9, 15));
        sink.flush();
        assertRow(10, 2);
    }

    @Test void raceBetweenObservationAndMutationCannotRegressRow() throws Exception {
        for (boolean existing : List.of(false, true)) {
            store.rows.clear();
            var old = sink();
            if (existing) {
                old.writeFeature(value(1, 12));
                old.flush();
            }
            old.writeFeature(value(1, 15));
            var paused = new CountDownLatch(1);
            var resume = new CountDownLatch(1);
            store.beforeNextWrite.set(() -> {
                paused.countDown();
                try { assertTrue(resume.await(5, TimeUnit.SECONDS)); }
                catch (InterruptedException ex) { throw new AssertionError(ex); }
            });
            var executor = Executors.newSingleThreadExecutor();
            try {
                var done = executor.submit(old::flush);
                assertTrue(paused.await(5, TimeUnit.SECONDS));
                var fresh = sink();
                fresh.writeFeature(value(2, 90));
                fresh.flush();
                resume.countDown();
                done.get(5, TimeUnit.SECONDS);
                assertRow(2, 90);
            } finally {
                resume.countDown();
                executor.shutdownNow();
            }
        }
    }

    @Test void emptyPublicationBlocksStaleInsertEvenIfFenceMovesDuringMutation() {
        var old = sink();
        store.beforeNextWrite.set(() -> store.fence(2));
        old.writeFeature(value(1, 15));
        old.flush();
        assertFalse(store.rows.containsKey(ROW));
        old.writeFeature(value(1, 22));
        old.flush();
        assertFalse(store.rows.containsKey(ROW));
    }

    @Test void partialFailureRetriesOnlyRemainingWritesAndRechecksTheirVersion() {
        var old = sink();
        old.writeFeature(value(1, 15));
        var second = value(1, 20);
        second.setCompositeKey("other");
        old.writeFeature(second);
        var last = value(1, 30);
        last.setCompositeKey("last");
        old.writeFeature(last);
        store.failRow = "probeE|other";
        assertThrows(IllegalStateException.class, old::flush);
        assertRow(1, 15);
        var fresh = sink();
        fresh.writeFeature(value(1, 30));
        var upgraded = value(2, 90);
        upgraded.setCompositeKey("other");
        fresh.writeFeature(upgraded);
        fresh.flush();
        old.flush();
        assertRow(1, 30);
        assertEquals("90", store.read("probeE|other", "total_val"));
        assertEquals("30", store.read("probeE|last", "total_val"));
    }

    @Test void reservedFenceCannotBeWrittenAsAnOrdinaryFeature() {
        var bad = value(1, 15);
        bad.setCompositeKey(BaselineNamespace.SENTINEL_KEY);
        assertThrows(IllegalArgumentException.class, () -> sink().writeFeature(bad));
        assertTrue(store.rows.isEmpty());
    }

    @Test void contentionIsBoundedAndUnconfirmedWriteCanBeRetried() {
        store.rejectConditionalWrites = true;
        var sink = sink();
        sink.writeFeature(value(1, 15));
        assertThrows(IllegalStateException.class, sink::flush);
        assertEquals(4, store.casAttempts);
        assertFalse(store.rows.containsKey(ROW));
        store.rejectConditionalWrites = false;
        sink.flush();
        assertRow(1, 15);
    }

    @Test void lostReplyDoesNotAllowReplayOverUpgrade() {
        store.failAfterPut = true;
        var old = sink();
        old.writeFeature(value(1, 15));
        assertThrows(IllegalStateException.class, old::flush);
        assertRow(1, 15);
        var fresh = sink();
        fresh.writeFeature(value(2, 90));
        fresh.flush();
        old.flush();
        assertRow(2, 90);
    }

    @Test void invalidStoredVersionFailsClosedAndAbortDiscardsPendingWrites() {
        var sink = sink();
        store.rows.put(ROW, new Put(Bytes.toBytes(ROW)).addColumn(CF, VERSION, Bytes.toBytes("unknown")));
        sink.writeFeature(value(1, 15));
        assertThrows(IllegalStateException.class, sink::flush);
        assertEquals("unknown", store.read(ROW, "feature_version"));
        sink.abortImmediately();
        sink.close();
        assertNull(store.read(ROW, "total_val"));
    }

    private void assertRow(int version, int total) {
        assertEquals(Integer.toString(version), store.read(ROW, "feature_version"));
        assertEquals(Integer.toString(version), store.read(ROW, "version"));
        assertEquals(Integer.toString(total), store.read(ROW, "total_val"));
    }

    /** Models the atomic row condition, not the order in which client calls are scheduled. */
    private static final class Store extends HBaseConnectionPool {
        final Map<String, Put> rows = new ConcurrentHashMap<>();
        final AtomicReference<Runnable> beforeNextWrite = new AtomicReference<>();
        String failRow;
        boolean rejectConditionalWrites, failAfterPut;
        int casAttempts;

        @Override public <T> T execute(HBaseClientSpec spec, HBaseAction<T> action) throws Exception {
            return action.run(proxy(Connection.class, (self, method, args) -> {
                if (method.getName().equals("getTable")) return table();
                throw new AssertionError(method);
            }));
        }

        private Table table() {
            return proxy(Table.class, (self, method, args) -> switch (method.getName()) {
                case "close" -> null;
                case "get" -> snapshot(Bytes.toString(((Get) args[0]).getRow()));
                case "put" -> { // Pre-fix unguarded batch, used only for the baseline reproduction.
                    for (Object put : (List<?>) args[0]) write((Put) put, null, false);
                    yield null;
                }
                case "checkAndMutate" -> condition((byte[]) args[0]);
                default -> throw new AssertionError(method);
            });
        }

        private Table.CheckAndMutateBuilder condition(byte[] key) {
            var expected = new AtomicReference<byte[]>();
            return proxy(Table.CheckAndMutateBuilder.class, (self, method, args) -> switch (method.getName()) {
                case "qualifier" -> { assertArrayEquals(VERSION, (byte[]) args[0]); yield self; }
                case "ifNotExists" -> self;
                case "ifEquals" -> { expected.set((byte[]) args[0]); yield self; }
                case "thenPut" -> { assertArrayEquals(key, ((Put) args[0]).getRow()); yield write((Put) args[0], expected.get(), true); }
                case "thenDelete" -> {
                    assertArrayEquals(key, ((Delete) args[0]).getRow());
                    synchronized (rows) {
                        if (!Arrays.equals(snapshot(Bytes.toString(key)).getValue(CF, VERSION), expected.get())) yield false;
                        rows.remove(Bytes.toString(key));
                        yield true;
                    }
                }
                default -> throw new AssertionError(method);
            });
        }

        private boolean write(Put put, byte[] expected, boolean guarded) throws IOException {
            var hook = beforeNextWrite.getAndSet(null);
            if (hook != null) hook.run();
            var key = Bytes.toString(put.getRow());
            synchronized (rows) {
                if (key.equals(failRow)) {
                    failRow = null;
                    throw new IOException("synthetic interruption");
                }
                if (guarded) {
                    casAttempts++;
                    if (rejectConditionalWrites || !Arrays.equals(expected, snapshot(key).getValue(CF, VERSION))) return false;
                }
                rows.put(key, put);
                if (failAfterPut) {
                    failAfterPut = false;
                    throw new IOException("synthetic lost reply");
                }
                return true;
            }
        }

        private void fence(int version) {
            rows.put(FENCE, new Put(Bytes.toBytes(FENCE)).addColumn(CF, VERSION, Bytes.toBytes(Integer.toString(version))));
        }

        private Result snapshot(String key) {
            var row = rows.get(key);
            if (row == null) return Result.EMPTY_RESULT;
            List<Cell> cells = new ArrayList<>(row.getFamilyCellMap().get(CF));
            cells.sort(Comparator.comparing(cell -> Bytes.toString(CellUtil.cloneQualifier(cell))));
            return Result.create(cells);
        }

        private String read(String key, String column) {
            return Bytes.toString(snapshot(key).getValue(CF, Bytes.toBytes(column)));
        }

        private static <T> T proxy(Class<T> type, InvocationHandler handler) {
            return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
        }
    }
}
