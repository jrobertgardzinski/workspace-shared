package com.jrobertgardzinski.orchestration;

import java.util.List;
import java.util.function.Supplier;

/**
 * The one door to every scenario (Mediator). The application layer does not call a scenario; it
 * asks the runner to, and the runner puts the scenario through its chain of links, outermost
 * first:
 * <ol>
 *   <li>metrics: the {@link OrchestrationListener} hears name, kind, time and result,</li>
 *   <li>retry: an {@link AllOrNothing} that lost a race runs again, each time in a fresh
 *       transaction,</li>
 *   <li>transaction: the one the scenario's kind promises,</li>
 *   <li>inbox, for {@link #runOnce} only: a message's step that already ran is skipped.</li>
 * </ol>
 *
 * <p>A scenario does not run another scenario (the kinds would mix: a {@code ReadOnly} calling an
 * {@code AllOrNothing} would write in a read-only transaction). Scenarios are joined by events.
 */
public final class OrchestrationRunner {

    /** How many times an {@link AllOrNothing} runs before a {@link VersionConflict} is final. */
    public static final int DEFAULT_ATTEMPTS_ON_CONFLICT = 3;

    private final Inbox inbox;
    private final List<Link> links;

    /** A runner with no listener and no inbox. */
    public OrchestrationRunner(Transactions transactions) {
        this(transactions, OrchestrationListener.NONE, Inbox.NONE, DEFAULT_ATTEMPTS_ON_CONFLICT);
    }

    public OrchestrationRunner(
                    Transactions transactions,
                    OrchestrationListener listener,
                    Inbox inbox,
                    int attemptsOnConflict) {
        this.inbox = inbox;
        this.links = List.of(
                new MetricsLink(listener),
                new ConflictRetryLink(attemptsOnConflict),
                new TransactionLink(transactions));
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

    public <I, O> O run(Orchestration<I, O> orchestration, I input) {
        return through(
                orchestration,
                () -> orchestration.execute(input));
    }

    /**
     * Runs a step a message asked for, once per message: a second delivery of the same
     * {@code messageId} is skipped. Only an {@link AllOrNothing}, because only there does the
     * note in the inbox commit with everything the step did.
     */
    public <I, O> Delivery<O> runOnce(String messageId, AllOrNothing<I, O> orchestration, I input) {
        InboxLink once = new InboxLink(inbox, messageId);
        return through(
                orchestration,
                () -> once.around(() -> orchestration.execute(input)));
    }

    private <R> R through(Orchestration<?, ?> orchestration, Supplier<R> scenario) {
        Supplier<R> chain = scenario;
        for (Link link : links.reversed()) {
            Supplier<R> rest = chain;
            chain = () -> link.around(orchestration, rest);
        }
        return chain.get();
    }
}
