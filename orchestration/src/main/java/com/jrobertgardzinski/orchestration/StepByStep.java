package com.jrobertgardzinski.orchestration;

import com.jrobertgardzinski.orchestration.transaction.Transactions;

/**
 * Every step commits on its own, so the scenario answers for its own consistency: retries,
 * compensations or a clean-up job.
 *
 * <p>This class opens no transaction around {@link #execute}, and never runs it again (its first
 * steps may have committed). Each step goes through the {@link Transactions} port the scenario is
 * given in its constructor, as a small transaction of its own; only then can a test double see
 * where one step ends and the next begins, and break the scenario between them. A step with an
 * effect beyond the database (an uploaded image, a sent request) may run twice after a crash, so
 * it has to be idempotent.
 *
 * <p>What comes next, what counts as abandoned and how to repair it belongs to the scenario. When
 * and how it runs (delivering the outbox's events, firing a clean-up from the clock) belongs to
 * infrastructure.
 *
 * <p>A scenario whose steps can be listed, each with its compensation, extends
 * {@link ResumableSteps} instead: then it takes itself back when a step cannot go on, and a message
 * can start it once, going on where it stopped after a crash.
 */
public abstract non-sealed class StepByStep<I, O> extends Orchestration<I, O> {

    protected StepByStep() {
    }

    /** No transaction around: the steps open their own. */
    @Override
    final O run(Transactions transactions, I input) {
        return execute(input);
    }
}
