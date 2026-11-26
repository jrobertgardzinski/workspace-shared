package com.jrobertgardzinski.orchestration;

/**
 * One scenario of a service: it calls the use cases and the ports, in an order and with a promise
 * about what commits together. That promise is its kind, and there are exactly three:
 * {@link AllOrNothing}, {@link StepByStep}, {@link ReadOnly}. The kind keeps its promise itself, in
 * a {@code final} {@link #run}: a scenario writes only {@link #execute}, and cannot change what
 * happens around it.
 *
 * <p>Nothing calls {@link #run} but {@link OrchestrationRunner}, and nothing calls {@link #execute}
 * but the kind's {@code run}. The compiler holds that line: {@code run} is package-private and
 * {@code execute} protected, so a controller, a listener or another scenario reaches neither. That
 * is what makes the runner the one door (a Mediator): it hands the kind the {@link Transactions}
 * engine, so the scenario never holds it, and it tells the metrics how every run went. Two gaps
 * stay open, both visible: a subclass may widen {@code execute} to public, and Java's
 * {@code protected} lets classes in the scenario's OWN package call it. Keep entry points
 * (application, infrastructure) in packages of their own.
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

    /** The scenario itself. Called by its kind only, inside whatever the kind promised. */
    protected abstract O execute(I input);

    /** Runs {@link #execute} the way the kind promised. Called by {@link OrchestrationRunner} only. */
    abstract O run(Transactions transactions, I input);

    /** Which of the three promises the scenario makes, for logs and metrics. */
    public abstract Kind kind();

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
