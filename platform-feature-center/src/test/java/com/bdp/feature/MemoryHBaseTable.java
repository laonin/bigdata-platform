package com.bdp.feature;

import org.apache.hadoop.hbase.CellComparator;
import org.apache.hadoop.hbase.client.*;
import org.apache.hadoop.hbase.util.Bytes;

import java.util.*;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Captures scan snapshots but evaluates each condition against the live row at mutation time. */
final class MemoryHBaseTable {
    final Table table = mock(Table.class);
    final Map<String, Result> rows = new TreeMap<>();
    final List<String> deleted = new ArrayList<>();
    final List<String> rejected = new ArrayList<>();
    Consumer<String> beforeMutation = ignored -> {};

    MemoryHBaseTable() throws Exception {
        when(table.get(any(Get.class))).thenAnswer(call -> get(call.<Get>getArgument(0).getRow()));
        when(table.getScanner(any(Scan.class))).thenAnswer(call -> {
            var scan = call.<Scan>getArgument(0);
            var scanner = mock(ResultScanner.class);
            String prefix = Bytes.toString(scan.getStartRow());
            var snapshot = rows.entrySet().stream().filter(e -> e.getKey().startsWith(prefix))
                    .map(Map.Entry::getValue).toList();
            when(scanner.iterator()).thenReturn(snapshot.iterator());
            return scanner;
        });
        when(table.checkAndMutate(any(byte[].class), any(byte[].class))).thenAnswer(call -> {
            byte[] key = call.getArgument(0);
            byte[] cf = call.getArgument(1);
            var cas = mock(Table.CheckAndMutateBuilder.class);
            when(cas.qualifier(any())).thenAnswer(q -> {
                byte[] qualifier = q.getArgument(0);
                assertArrayEquals(Bytes.toBytes("feature_version"), qualifier);
                when(cas.ifNotExists()).thenAnswer(m -> condition(key, cf, qualifier, null));
                when(cas.ifEquals(any())).thenAnswer(m -> condition(key, cf, qualifier, m.getArgument(0)));
                return cas;
            });
            return cas;
        });
    }

    private synchronized Result get(byte[] key) {
        return rows.getOrDefault(Bytes.toString(key), Result.EMPTY_RESULT);
    }

    private Table.CheckAndMutateBuilder condition(byte[] key, byte[] cf, byte[] qualifier, byte[] expected)
            throws Exception {
        var cas = mock(Table.CheckAndMutateBuilder.class);
        when(cas.thenPut(any())).thenAnswer(call -> mutate(key, cf, qualifier, expected, call.getArgument(0)));
        when(cas.thenDelete(any())).thenAnswer(call -> mutate(key, cf, qualifier, expected, call.getArgument(0)));
        return cas;
    }

    private boolean mutate(byte[] key, byte[] cf, byte[] qualifier, byte[] expected, Mutation mutation) {
        String name = Bytes.toString(key);
        String point = (mutation instanceof Put ? "PUT " : "DELETE ") + name;
        beforeMutation.accept(point);
        synchronized (this) {
            assertArrayEquals(key, mutation.getRow());
            if (!Arrays.equals(expected, get(key).getValue(cf, qualifier))) {
                rejected.add(point);
                return false;
            }
            if (mutation instanceof Put put) {
                var cells = new ArrayList<>(put.getFamilyCellMap().get(cf));
                cells.sort(CellComparator.getInstance());
                Result old = rows.put(name, Result.create(cells));
                if (!name.endsWith("|__bdp_version_fence__")) assertNull(old, "Old row was not deleted");
            } else {
                long bounded = mutation.getFamilyCellMap().get(cf).get(0).getTimestamp();
                assertEquals(get(key).listCells().stream().mapToLong(cell -> cell.getTimestamp()).max().orElseThrow(), bounded);
                deleted.add(name);
                rows.remove(name);
            }
            return true;
        }
    }
}
