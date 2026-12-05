package com.jrobertgardzinski.orchestration.test;

import com.jrobertgardzinski.orchestration.once.Progress;
import com.jrobertgardzinski.orchestration.transaction.VersionConflict;

import java.util.HashMap;
import java.util.Map;

/**
 * Where every process stands, in tests: a move made inside a transaction counts only once that
 * transaction commits, and a rollback takes it back with the step it counted, so the next delivery
 * reads the process where the last committed step left it.
 */
public final class InMemoryProgress implements Progress, FakeTransactions.Participant {

    private final FakeTransactions transactions;
    private final Map<String, Position> committed = new HashMap<>();
    private final Map<String, Position> staged = new HashMap<>();

    public InMemoryProgress(FakeTransactions transactions) {
        this.transactions = transactions;
        transactions.enlist(this);
    }

    @Override
    public Position of(String process) {
        return staged.getOrDefault(process, committed.getOrDefault(process, Position.START));
    }

    @Override
    public void move(String process, Position from, Position to) {
        transactions.requireWritable();
        if (!of(process).equals(from)) {
            throw new VersionConflict(process + " no longer stands at " + from + " but at " + of(process));
        }
        staged.put(process, to);
        if (!transactions.isOpen()) {
            commit();
        }
    }

    /** Where every process stood after its last commit. */
    public Map<String, Position> committed() {
        return Map.copyOf(committed);
    }

    @Override
    public void begin() {
        staged.clear();
    }

    @Override
    public void commit() {
        committed.putAll(staged);
        staged.clear();
    }

    @Override
    public void rollback() {
        staged.clear();
    }
}
