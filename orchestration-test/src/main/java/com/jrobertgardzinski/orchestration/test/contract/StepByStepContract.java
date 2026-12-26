package com.jrobertgardzinski.orchestration.test.contract;

import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.orchestration.StepByStep;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

/**
 * What every {@link StepByStep} must pass: whichever step the process dies after, the repair
 * (a retry, {@code resume}, a clean-up) leaves the world consistent, everything done or nothing;
 * and every step run twice ends where one run ends (idempotence).
 *
 * <p>The test first runs the scenario cleanly and counts its steps (commits), then breaks it after
 * each one in turn, each time in a fresh {@link World}. A scenario that catches the failure and
 * compensates on the spot passes too: the contract judges the end state, not the road to it.
 */
public abstract class StepByStepContract<I, O> {

    /** One world: its engine, its scenario, and what infrastructure would do after a crash. */
    protected interface World<I, O> {

        FakeTransactions transactions();

        StepByStep<I, O> orchestration();

        I input();

        /** What infrastructure does after a crash: deliver the outbox's events again, fire the clean-up. */
        void repair(OrchestrationRunner runner);

        boolean allDone();

        boolean noneDone();

        /**
         * What a run left behind, for the idempotence check against ANOTHER world: nothing in it may
         * differ between two fresh worlds (random ids, clock readings).
         */
        Object state();
    }

    /** A fresh world on every call. */
    protected abstract World<I, O> world();

    @Test
    @DisplayName("contract: nothing is done before the run, everything after a clean one")
    void a_clean_run_does_everything() {
        World<I, O> world = world();
        assertThat(world.noneDone()).as("a fresh world has nothing done").isTrue();

        run(world);

        assertThat(world.allDone()).as("a clean run does everything").isTrue();
    }

    @TestFactory
    @DisplayName("contract: a crash after any step is repaired into all or nothing")
    Stream<DynamicTest> a_crash_after_any_step_is_repaired() {
        World<I, O> probe = world();
        int before = probe.transactions().commits();
        run(probe);
        int steps = probe.transactions().commits() - before;
        assertThat(steps).as("every step goes through Transactions, so a clean run commits").isPositive();

        return IntStream.rangeClosed(1, steps).mapToObj(step -> dynamicTest(
                "a crash right after step " + step + " of " + steps,
                () -> {
                    World<I, O> world = world();
                    world.transactions().failAfterCommit(step);
                    OrchestrationRunner runner = new OrchestrationRunner(world.transactions());
                    try {
                        runner.run(world.orchestration(), world.input());
                    } catch (FakeTransactions.InjectedFailure crash) {
                        // the process died here; the repair below is what comes after
                    }

                    world.repair(runner);

                    assertThat(world.allDone() || world.noneDone())
                            .as("after the repair everything is done or nothing is")
                            .isTrue();
                }));
    }

    @Test
    @DisplayName("contract: every step run twice ends where one run ends")
    void every_step_is_idempotent() {
        World<I, O> once = world();
        run(once);
        World<I, O> twice = world();
        twice.transactions().repeatEachTransaction();

        run(twice);

        assertThat(twice.allDone()).isTrue();
        assertThat(twice.state()).isEqualTo(once.state());
    }

    private void run(World<I, O> world) {
        new OrchestrationRunner(world.transactions()).run(world.orchestration(), world.input());
    }
}
