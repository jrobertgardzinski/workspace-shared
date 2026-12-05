package com.jrobertgardzinski.orchestration.transaction;

import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.orchestration.ResumableSteps;
import com.jrobertgardzinski.orchestration.StepByStep;

import java.util.function.Supplier;

/**
 * The transaction engine, as a port. Spring's or Micronaut's implementation lives in
 * infrastructure, the test double in orchestration-test.
 *
 * <p>The contract every implementation keeps:
 * <ul>
 *   <li>the work's writes commit together when it returns, and roll back together when it throws;
 *       the exception then goes on unchanged,</li>
 *   <li>a call made while a transaction is open JOINS it rather than opening another (what Spring
 *       does by default): it commits and rolls back with the outer one,</li>
 *   <li>a write that loses a race to another transaction surfaces as {@link VersionConflict},
 *       whatever the framework calls it.</li>
 * </ul>
 *
 * <p>{@link AllOrNothing} never sees this port: the runner calls it on the scenario's behalf.
 * {@link StepByStep} and {@link ResumableSteps} are given it, to commit each step on its own.
 */
public interface Transactions {

    <T> T inTransaction(Supplier<T> work);

    /** The same, read-only: a write inside is refused, by the database or by the engine. */
    <T> T inReadOnlyTransaction(Supplier<T> work);
}
