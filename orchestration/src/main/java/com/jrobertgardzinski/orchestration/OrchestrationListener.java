package com.jrobertgardzinski.orchestration;

import java.time.Duration;

/**
 * Hears about every run of every scenario: the one place for logs and metrics. The runner calls
 * it; Micrometer or a logger implements it in infrastructure, because this library knows no
 * metrics library.
 *
 * <p>A listener that throws does not change how the run ended: the runner logs it and goes on.
 */
@FunctionalInterface
public interface OrchestrationListener {

    OrchestrationListener NONE = run -> {
    };

    void finished(Run run);

    /**
     * One run, after it ended.
     *
     * @param orchestration the scenario's name ({@link Orchestration#name()})
     * @param kind          its kind
     * @param took          from the runner's first link to its last, the commit included
     * @param result        the simple name of what it answered (a {@code Result} variant such as
     *                      {@code Sent} or {@code Throttled}; {@code void} for none, {@code Duplicate}
     *                      for a message seen before), or of the exception it threw
     * @param failed        whether it threw
     */
    record Run(
            String orchestration,
            Orchestration.Kind kind,
            Duration took,
            String result,
            boolean failed) {
    }
}
