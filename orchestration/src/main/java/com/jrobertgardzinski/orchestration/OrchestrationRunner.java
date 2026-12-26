package com.jrobertgardzinski.orchestration;

import com.jrobertgardzinski.orchestration.listener.OrchestrationListener;
import com.jrobertgardzinski.orchestration.once.Inbox;
import com.jrobertgardzinski.orchestration.once.Progress;
import com.jrobertgardzinski.orchestration.transaction.Transactions;

/**
 * The one door to every scenario (Mediator). The application layer does not call a scenario; it
 * asks the runner to, and the runner hands the scenario's kind the {@link Transactions} engine, so
 * the kind keeps its promise ({@link AllOrNothing}: one transaction, again after a lost race;
 * {@link ReadOnly}: a read-only one; {@link StepByStep} and {@link ResumableSteps}: none, their
 * steps open their own), and tells the {@link OrchestrationListener} how the run ended.
 *
 * <p>A scenario does not run another scenario (the kinds would mix: a {@code ReadOnly} calling an
 * {@code AllOrNothing} would write in a read-only transaction). Scenarios are joined by events.
 */
public final class OrchestrationRunner {

    private final Transactions transactions;
    private final Metrics metrics;
    private final Inbox inbox;

    /** A runner with no listener and no inbox. */
    public OrchestrationRunner(Transactions transactions) {
        this(transactions, OrchestrationListener.NONE, Inbox.NONE);
    }

    public OrchestrationRunner(
                    Transactions transactions,
                    OrchestrationListener listener,
                    Inbox inbox) {
        this.transactions = transactions;
        this.metrics = new Metrics(listener);
        this.inbox = inbox;
    }

    /**
     * What {@link #runOnce} answers: the step's own answer, or word that the message was handled
     * before and the step did not run.
     */
    public sealed interface Delivery<O> {

        record Handled<O>(O answer) implements Delivery<O> {
        }

        record Duplicate<O>() implements Delivery<O> {
        }
    }

    /** What {@link #runOnceOrElse} answers. */
    public sealed interface Attempt<O> {

        /** The step committed, or the message had been handled before. */
        record Succeeded<O>(Delivery<O> delivery) implements Attempt<O> {
        }

        /** The step failed with {@code failure} and left nothing; the fallback committed in its place. */
        record FellBack<O>(RuntimeException failure) implements Attempt<O> {
        }
    }

    public <I, O> O run(Orchestration<I, O> orchestration, I input) {
        return metrics.around(
                orchestration,
                () -> orchestration.run(transactions, input));
    }

    /**
     * Runs a step a message asked for, once per message: a second delivery of the same
     * {@code messageId} is skipped. An {@link AllOrNothing} here, because only there does the
     * note in the inbox commit with everything the step did; steps that commit one by one run once
     * as a {@link ResumableSteps}, through the overload below.
     */
    public <I, O> Delivery<O> runOnce(String messageId, AllOrNothing<I, O> orchestration, I input) {
        return metrics.around(
                orchestration,
                () -> orchestration.runOnce(transactions, inbox, messageId, input));
    }

    /**
     * Runs a step a message asked for and, when it fails, the step that settles the same message the
     * other way. Two transactions: the first one's rollback takes the note in the inbox back too, so
     * the fallback is the message's first handling. When the fallback fails as well, its exception
     * leaves here and the broker delivers the message again.
     *
     * <p>For a message whose sender waits for an answer either way; a step that may simply be tried
     * again wants {@link #runOnce} and the broker's retry.
     */
    public <I, O, J> Attempt<O> runOnceOrElse(
                    String messageId,
                    AllOrNothing<I, O> orchestration, I input,
                    AllOrNothing<J, ?> fallback, J fallbackInput) {
        try {
            return new Attempt.Succeeded<>(runOnce(messageId, orchestration, input));
        } catch (RuntimeException failure) {
            runOnce(messageId, fallback, fallbackInput);
            return new Attempt.FellBack<>(failure);
        }
    }

    /**
     * Runs the steps a message started, as that message's process: a second delivery of the same
     * {@code messageId} goes on from the first step that did not commit, and is skipped when the
     * process already finished. No inbox: the scenario's {@link Progress} is its memory, moving in
     * every step's own transaction.
     */
    public <I> Delivery<ResumableSteps.Ending> runOnce(String messageId, ResumableSteps<I> steps, I input) {
        return metrics.around(
                steps,
                () -> steps.runOnce(messageId, input));
    }
}
