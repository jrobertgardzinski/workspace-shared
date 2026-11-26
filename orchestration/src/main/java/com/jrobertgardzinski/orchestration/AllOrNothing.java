package com.jrobertgardzinski.orchestration;

/**
 * The whole scenario is one transaction: a failure in any step takes every step back.
 *
 * <p>The runner opens the transaction around {@link #execute}; the scenario never sees the
 * {@link Transactions} engine, so it has no way to step outside the one the runner opened. For the
 * same reason it has no effects beyond the database (no Kafka, HTTP, object store or search index
 * inside): an event leaves through the outbox, which commits with the rest. That is also what
 * makes it safe for the runner to run it again on a {@link VersionConflict}.
 */
public abstract non-sealed class AllOrNothing<I, O> extends Orchestration<I, O> {

    protected AllOrNothing() {
    }
}
