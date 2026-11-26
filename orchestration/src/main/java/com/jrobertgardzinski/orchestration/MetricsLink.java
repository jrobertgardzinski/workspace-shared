package com.jrobertgardzinski.orchestration;

import java.time.Duration;
import java.util.function.Supplier;

/** Tells the {@link OrchestrationListener} how every run ended and how long it took. */
final class MetricsLink implements Link {

    private static final System.Logger LOG = System.getLogger(MetricsLink.class.getName());

    private final OrchestrationListener listener;

    MetricsLink(OrchestrationListener listener) {
        this.listener = listener;
    }

    @Override
    public <R> R around(Orchestration<?, ?> orchestration, Supplier<R> rest) {
        long start = System.nanoTime();
        R answer;
        try {
            answer = rest.get();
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
                orchestration.kind(),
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

    private static String nameOf(Object answer) {
        return switch (answer) {
            case null -> "void";
            case OrchestrationRunner.Delivery.Handled<?> handled -> nameOf(handled.answer());
            case OrchestrationRunner.Delivery.Duplicate<?> duplicate -> "Duplicate";
            default -> answer.getClass().getSimpleName();
        };
    }
}
