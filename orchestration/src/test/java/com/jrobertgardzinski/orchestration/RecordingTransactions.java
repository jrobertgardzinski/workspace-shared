package com.jrobertgardzinski.orchestration;

import com.jrobertgardzinski.orchestration.transaction.Transactions;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * Writes down every transaction it opens and how each ended. A nested call joins the open one, as
 * the contract asks. The full test double (rollback of state, injected failures) is in
 * orchestration-test; this library's own tests only need to see the boundaries.
 */
final class RecordingTransactions implements Transactions {

    final List<String> log = new ArrayList<>();
    private int depth;
    private boolean readOnly;

    @Override
    public <T> T inTransaction(Supplier<T> work) {
        return run(work, false);
    }

    @Override
    public <T> T inReadOnlyTransaction(Supplier<T> work) {
        return run(work, true);
    }

    boolean open() {
        return depth > 0;
    }

    boolean readOnly() {
        return open() && readOnly;
    }

    private <T> T run(Supplier<T> work, boolean readOnlyWork) {
        if (depth > 0) {
            log.add("join");
            depth++;
            try {
                return work.get();
            } finally {
                depth--;
            }
        }
        log.add(readOnlyWork ? "begin read-only" : "begin");
        depth = 1;
        readOnly = readOnlyWork;
        try {
            T result = work.get();
            log.add("commit");
            return result;
        } catch (RuntimeException failure) {
            log.add("rollback");
            throw failure;
        } finally {
            depth = 0;
            readOnly = false;
        }
    }
}
