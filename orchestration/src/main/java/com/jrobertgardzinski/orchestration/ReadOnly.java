package com.jrobertgardzinski.orchestration;

/**
 * The scenario reads and writes nothing.
 *
 * <p>This class opens a read-only transaction around {@link #execute}. The first guard against a
 * write is the scenario's constructor: it takes reading interfaces only ({@code MemeReader}, never
 * {@code MemeWriter}), so there is no {@code save} to call. The read-only transaction is the
 * second guard, in production; the test double refuses every write, in tests.
 *
 * <p>Named {@code ReadOnly}, not {@code Query}: infrastructure would meet Spring's {@code @Query}.
 */
public abstract non-sealed class ReadOnly<I, O> extends Orchestration<I, O> {

    protected ReadOnly() {
    }

    @Override
    final O run(Transactions transactions, I input) {
        return transactions.inReadOnlyTransaction(
                () -> execute(input));
    }

    @Override
    public final Kind kind() {
        return Kind.READ_ONLY;
    }
}
