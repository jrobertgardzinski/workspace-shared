package com.jrobertgardzinski.orchestration;

import com.jrobertgardzinski.orchestration.listener.OrchestrationListener;

import java.time.Duration;
import java.util.function.Supplier;

/** Tells the {@link OrchestrationListener} how every run ended and how long it took. */
final class Metrics {

    private static final System.Logger LOG = System.getLogger(Metrics.class.getName());

    private final OrchestrationListener listener;

    Metrics(OrchestrationListener listener) {
        this.listener = listener;
    }

    <R> R around(Orchestration<?, ?> orchestration, Supplier<R> run) {
        long start = System.nanoTime();
        R answer;
        try {
            answer = run.get();
        } catch (RuntimeException failure) {
            tell(orchestration, start, failure.getClass().getSimpleName(), true);
            throw failure;
        }
        tell(orchestration, start, nameOf(answer), false);
        return answer;
    }

    private void tell(Orchestration<?, ?> orchestration, long start, String result, boolean failed) {
        OrchestrationListener.Run run = new OrchestrationListener.Run(
                orchestration.name(),
                kindOf(orchestration),
                Duration.ofNanos(System.nanoTime() - start),
                result,
                failed);
        try {
            listener.finished(run);
        } catch (RuntimeException listenerFailed) {
            // the run is over and its answer stands; a broken metrics backend may not change it
            LOG.log(System.Logger.Level.WARNING, "the listener failed on " + run, listenerFailed);
        }
    }

    /** The sealed hierarchy is the list of kinds: a fifth one breaks this switch's compilation. */
    private static String kindOf(Orchestration<?, ?> orchestration) {
        Class<?> kind = switch (orchestration) {
            case AllOrNothing<?, ?> allOrNothing -> AllOrNothing.class;
            case StepByStep<?, ?> stepByStep -> StepByStep.class;
            case ResumableSteps<?> resumableSteps -> ResumableSteps.class;
            case ReadOnly<?, ?> readOnly -> ReadOnly.class;
        };
        return kind.getSimpleName();
    }

    private static String nameOf(Object answer) {
        return switch (answer) {
            case null -> "void";
            case OrchestrationRunner.Delivery.Handled<?> handled -> nameOf(handled.answer());
            case OrchestrationRunner.Delivery.Duplicate<?> duplicate -> "Duplicate";
            default -> answer.getClass().getSimpleName();
        };
    }
}
