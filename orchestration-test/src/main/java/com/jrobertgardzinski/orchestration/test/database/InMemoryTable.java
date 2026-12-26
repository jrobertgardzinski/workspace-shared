package com.jrobertgardzinski.orchestration.test.database;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * A table in memory that takes its changes back on rollback (Memento): it copies its rows when the
 * outermost transaction opens and puts the copy back when that transaction rolls back. A service's
 * in-memory repository keeps its rows in one of these instead of a bare map.
 *
 * <p>The copy is shallow, so the values must be immutable (records), as rows are.
 */
public final class InMemoryTable<K, V> implements FakeTransactions.Participant {

    private final FakeTransactions transactions;
    private Map<K, V> rows = new LinkedHashMap<>();
    private Map<K, V> memento;

    public InMemoryTable(FakeTransactions transactions) {
        this.transactions = transactions;
        transactions.enlist(this);
    }

    public Optional<V> find(K key) {
        return Optional.ofNullable(rows.get(key));
    }

    public List<V> all() {
        return List.copyOf(rows.values());
    }

    public void put(K key, V value) {
        transactions.requireWritable();
        rows.put(key, value);
    }

    public void remove(K key) {
        transactions.requireWritable();
        rows.remove(key);
    }

    /** A copy of the rows, for a test to compare before and after. */
    public Map<K, V> snapshot() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(rows));
    }

    @Override
    public void begin() {
        memento = new LinkedHashMap<>(rows);
    }

    @Override
    public void commit() {
        memento = null;
    }

    @Override
    public void rollback() {
        rows = memento;
        memento = null;
    }
}
