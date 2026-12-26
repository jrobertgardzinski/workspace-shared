package com.jrobertgardzinski.orchestration.test;

import com.jrobertgardzinski.orchestration.transaction.Transactions;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * A {@link Transactions} engine in memory that keeps the real one's contract and breaks on request.
 *
 * <ul>
 *   <li>A nested call joins the open transaction, as Spring's does.</li>
 *   <li>Everything that keeps state like a table ({@link InMemoryTable}, {@link InMemoryOutbox},
 *       {@link InMemoryInbox}) is a {@link Participant}: it hears the outermost transaction begin,
 *       commit or roll back, and takes its changes back on a rollback.</li>
 *   <li>Inside a read-only transaction every participant's write is refused.</li>
 *   <li>Failures on request: {@link #failBeforeCommit()} breaks the next transaction just before its
 *       commit (an {@code AllOrNothing} must leave no trace), {@link #failAfterCommit(int)} lets the
 *       k-th transaction from now commit and then throws (a process dying between two steps of a
 *       {@code StepByStep}), {@link #repeatEachTransaction()} runs every read-write transaction's
 *       work a second time (a redelivered step, for the idempotence check).</li>
 *   <li>One engine is one database. Made by an {@link Architecture}, it also refuses what reaches past
 *       it: a write or a transaction here while another database of the architecture has a transaction
 *       open ({@link Architecture.DistributedTransaction}).</li>
 * </ul>
 *
 * <p>Single-threaded, like the tests that use it. Races are a real database's job (Testcontainers).
 */
public final class FakeTransactions implements Transactions {

    /** Keeps state like a database table does: hears the outermost transaction's boundaries. */
    public interface Participant {

        /** The outermost transaction opened: remember the state to go back to (Memento). */
        void begin();

        void commit();

        /** Go back to the state remembered at {@link #begin()}. */
        void rollback();
    }

    /** A failure the test asked for. Nothing in production throws it. */
    public static final class InjectedFailure extends RuntimeException {

        public InjectedFailure(String message) {
            super(message);
        }
    }

    /** A participant was asked to write inside a read-only transaction. */
    public static final class WriteInReadOnlyTransaction extends IllegalStateException {

        public WriteInReadOnlyTransaction() {
            super("a write inside a read-only transaction");
        }
    }

    /** Null for an engine made on its own: then it is the only database there is. */
    private final Architecture architecture;
    private final String name;
    private final List<Participant> participants = new ArrayList<>();
    private int depth;
    private boolean readOnly;
    private int commits;
    private boolean failBeforeNextCommit;
    private int failAfterCommitNumber;
    private boolean repeatEach;

    /** One database, and nothing else in the test to reach past it into. */
    public FakeTransactions() {
        this(null, "the database");
    }

    FakeTransactions(Architecture architecture, String name) {
        this.architecture = architecture;
        this.name = name;
    }

    String name() {
        return name;
    }

    public void enlist(Participant participant) {
        participants.add(participant);
    }

    @Override
    public <T> T inTransaction(Supplier<T> work) {
        return open(work, false);
    }

    @Override
    public <T> T inReadOnlyTransaction(Supplier<T> work) {
        return open(work, true);
    }

    public boolean isOpen() {
        return depth > 0;
    }

    /**
     * Throws when the open transaction is read-only, or when another database of the architecture has a
     * transaction open. A write outside any transaction commits alone.
     */
    public void requireWritable() {
        if (architecture != null) {
            architecture.writing(this);
        }
        if (isOpen() && readOnly) {
            throw new WriteInReadOnlyTransaction();
        }
    }

    /** How many outermost transactions have committed so far. */
    public int commits() {
        return commits;
    }

    /** The next outermost transaction rolls back just before its commit and throws {@link InjectedFailure}. */
    public void failBeforeCommit() {
        failBeforeNextCommit = true;
    }

    /** The k-th outermost transaction from now commits, then throws {@link InjectedFailure}. */
    public void failAfterCommit(int k) {
        if (k < 1) {
            throw new IllegalArgumentException("k counts commits from now, starting at 1, not " + k);
        }
        failAfterCommitNumber = commits + k;
    }

    /** From now on every read-write transaction's work runs twice, each time in its own transaction. */
    public void repeatEachTransaction() {
        repeatEach = true;
    }

    private <T> T open(Supplier<T> work, boolean readOnlyWork) {
        if (isOpen()) {
            depth++;
            try {
                return work.get();
            } finally {
                depth--;
            }
        }
        T answer = once(work, readOnlyWork);
        if (repeatEach && !readOnlyWork) {
            once(work, readOnlyWork);
        }
        return answer;
    }

    private <T> T once(Supplier<T> work, boolean readOnlyWork) {
        if (architecture != null) {
            architecture.opening(this, readOnlyWork);
        }
        List<Participant> enlisted = List.copyOf(participants);
        depth = 1;
        readOnly = readOnlyWork;
        enlisted.forEach(Participant::begin);
        T answer;
        try {
            answer = work.get();
            if (failBeforeNextCommit) {
                failBeforeNextCommit = false;
                throw new InjectedFailure("the transaction broke just before its commit");
            }
        } catch (RuntimeException | Error failure) {
            close();
            enlisted.reversed().forEach(Participant::rollback);
            throw failure;
        }
        close();
        enlisted.forEach(Participant::commit);
        commits++;
        if (commits == failAfterCommitNumber) {
            failAfterCommitNumber = 0;
            throw new InjectedFailure("the process died right after commit no. " + commits);
        }
        return answer;
    }

    private void close() {
        depth = 0;
        readOnly = false;
    }
}
