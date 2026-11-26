package com.jrobertgardzinski.orchestration;

/**
 * One scenario of a service: it calls the use cases and the ports, in an order and with a promise
 * about what commits together. That promise is its kind, and there are exactly three:
 * {@link AllOrNothing}, {@link StepByStep}, {@link ReadOnly}.
 *
 * <p>Nothing calls {@link #execute} but {@link OrchestrationRunner}. The compiler holds that line:
 * {@code execute} is protected, and the runner is the only class in this package that calls it, so
 * a controller, a listener or another scenario cannot reach it. That is what makes the runner the
 * one door (a Mediator): whatever it does around a scenario (the transaction, the metrics, the
 * inbox) happens every time. Two gaps stay open, both visible: a subclass may widen
 * {@code execute} to public, and Java's {@code protected} lets classes in the scenario's OWN
 * package call it. Keep entry points (application, infrastructure) in packages of their own.
 *
 * <p>{@code execute} takes one argument. A scenario that needs several takes a record nested in its
 * own class, the twin of its nested {@code Result}.
 *
 * @param <I> what the scenario is given
 * @param <O> what it answers
 */
public abstract sealed class Orchestration<I, O> permits AllOrNothing, StepByStep, ReadOnly {

    Orchestration() {
    }

    /** The scenario itself. Called by {@link OrchestrationRunner} only. */
    protected abstract O execute(I input);

    /** The kind, read from the class: a new kind breaks the compilation of this switch. */
    public final Kind kind() {
        return switch (this) {
            case AllOrNothing<?, ?> allOrNothing -> Kind.ALL_OR_NOTHING;
            case StepByStep<?, ?> stepByStep -> Kind.STEP_BY_STEP;
            case ReadOnly<?, ?> readOnly -> Kind.READ_ONLY;
        };
    }

    /** The name logs and metrics know the scenario by: its class's simple name. */
    public final String name() {
        String simple = getClass().getSimpleName();
        return simple.isEmpty() ? getClass().getName() : simple;
    }

    /** The three promises a scenario can make. */
    public enum Kind {
        ALL_OR_NOTHING,
        STEP_BY_STEP,
        READ_ONLY
    }
}
