package com.jrobertgardzinski.orchestration;

import com.jrobertgardzinski.orchestration.once.Progress;
import com.jrobertgardzinski.orchestration.transaction.Transactions;

import java.util.List;

/**
 * Every step commits on its own, as in a {@link StepByStep}, but here the scenario lists its steps,
 * so the kind can take them back and, run once per message, go on where it stopped (todo.md 2.3:
 * Command with undo, Memento, Template Method).
 *
 * <p>Every step is a {@link Step}: done in a transaction of its own, taken back by its
 * compensation. A step that cannot go on throws {@link CannotContinue}; its own transaction rolls
 * back, and the steps before it are compensated, the last one first, each in a transaction of its
 * own. Any other exception is a crash: it goes on to the caller unchanged, and nothing is taken back.
 *
 * <p>Run by {@link OrchestrationRunner#run}, the scenario has no memory: a crash between two steps
 * is left to a repair, as in a {@code StepByStep} (a clean-up from the clock). Run by
 * {@link OrchestrationRunner#runOnce(String, ResumableSteps, Object)}, the message is the process:
 * its {@link Progress} moves in each step's transaction, so the next delivery of the same message
 * goes on from the first step that did not commit, a taking-back goes on taking back, and a process
 * that finished either way is a {@code Duplicate}. That is what lets an asynchronous chain carry
 * steps that commit one by one: delivered at least once, and still every step's database work
 * exactly once.
 * A step with an effect beyond the database (a request, an upload) may still run twice, when the
 * process dies after the effect and before the commit, so it has to be idempotent.
 *
 * <p>The steps are a fixed list. A process resumed after a deploy that changed the list would count
 * its standing steps against a different one.
 *
 * @param <I> what every step is given: for a process a message started, the message's payload
 */
public abstract non-sealed class ResumableSteps<I> extends Orchestration<I, ResumableSteps.Ending> {

    private final Transactions transactions;
    private final Progress progress;

    /**
     * @param progress where every process stands; {@link Progress#NONE} for a scenario that is never
     *                 run once per message
     */
    protected ResumableSteps(Transactions transactions, Progress progress) {
        this.transactions = transactions;
        this.progress = progress;
    }

    /** One step: done in a transaction of its own, taken back by its compensation (Command, with undo). */
    public interface Step<I> {

        /** Does the step; throws {@link CannotContinue} when the process has to be taken back instead. */
        void execute(I input) throws CannotContinue;

        /** Takes the step back, after a later one could not go on. */
        void compensate(I input);
    }

    /** A step could not go on, and trying again will not change that: the process is taken back. */
    public static class CannotContinue extends Exception {

        public CannotContinue(String reason) {
            super(reason);
        }
    }

    /** How a process ended. */
    public sealed interface Ending {

        /** Every step stands. */
        record Completed() implements Ending {
        }

        /** A step could not go on, and the ones before it were taken back. */
        record Undone() implements Ending {
        }
    }

    /** The steps, in order; the same list every time, because a resumed process counts against it. */
    protected abstract List<Step<I>> steps();

    /** No transaction around: every step, and every compensation, opens its own. */
    @Override
    final Ending run(Transactions transactions, I input) {
        return execute(input);
    }

    /** Without memory: the steps in order, and the standing ones taken back when one cannot go on. */
    @Override
    protected final Ending execute(I input) {
        return goOn(Progress.NONE, name(), Progress.Position.START, steps(), input);
    }

    /** Once per message: the message is the process, and its progress commits with every step. */
    final OrchestrationRunner.Delivery<Ending> runOnce(String messageId, I input) {
        String process = name() + "/" + messageId;
        List<Step<I>> steps = steps();
        Progress.Position at = transactions.inReadOnlyTransaction(() -> progress.of(process));

        if (
                finished(at, steps)
        ) {
            return new OrchestrationRunner.Delivery.Duplicate<>();
        }

        return new OrchestrationRunner.Delivery.Handled<>(
                goOn(progress, process, at, steps, input));
    }

    private Ending goOn(Progress progress, String process, Progress.Position at, List<Step<I>> steps, I input) {

        Progress.Position position = at;

        while (
                !position.undoing() && position.standing() < steps.size()
        ) {
            Step<I> step = steps.get(position.standing());
            Progress.Position from = position;
            Progress.Position done = new Progress.Position(from.standing() + 1, false);
            try {
                transactions.inTransaction(() -> {
                    try {
                        step.execute(input);
                    } catch (CannotContinue cannotContinue) {
                        // out of the step's transaction, so that it rolls back
                        throw new Stopped(cannotContinue);
                    }
                    progress.move(process, from, done);
                    return null;
                });
            } catch (Stopped stopped) {
                return takeBack(progress, process, from, steps, input);
            }
            position = done;
        }

        if (
                !position.undoing()
        ) {
            return new Ending.Completed();
        }

        return takeBack(progress, process, position, steps, input);
    }

    /** The standing steps, the last one first, each compensated in a transaction of its own. */
    private Ending takeBack(Progress progress, String process, Progress.Position at, List<Step<I>> steps, I input) {

        Progress.Position position = at;

        while (
                position.standing() > 0
        ) {
            Step<I> step = steps.get(position.standing() - 1);
            Progress.Position from = position;
            Progress.Position undone = new Progress.Position(from.standing() - 1, true);
            transactions.inTransaction(() -> {
                step.compensate(input);
                progress.move(process, from, undone);
                return null;
            });
            position = undone;
        }

        if (
                !position.undoing()
        ) {
            // the first step could not go on: nothing to take back, but the process is over
            Progress.Position from = position;
            transactions.inTransaction(() -> {
                progress.move(process, from, new Progress.Position(0, true));
                return null;
            });
        }

        return new Ending.Undone();
    }

    private static boolean finished(Progress.Position at, List<?> steps) {
        return at.undoing()
                ? at.standing() == 0
                : at.standing() >= steps.size();
    }

    /** Carries a step's {@link CannotContinue} out of its transaction, which then rolls back. */
    private static final class Stopped extends RuntimeException {

        Stopped(CannotContinue cause) {
            super(cause.getMessage(), cause, false, false);
        }
    }
}
