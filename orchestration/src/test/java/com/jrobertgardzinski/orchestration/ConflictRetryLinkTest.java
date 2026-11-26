package com.jrobertgardzinski.orchestration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConflictRetryLinkTest {

    private final ConflictRetryLink link = new ConflictRetryLink(3);

    @Test
    @DisplayName("an AllOrNothing that lost a race runs again, and its next answer stands")
    void all_or_nothing_runs_again_after_a_conflict() {
        int[] attempts = new int[1];

        String answer = link.around(
                Scenarios.allOrNothing(input -> input),
                losingTimes(2, attempts));

        assertThat(answer).isEqualTo("won on attempt 3");
        assertThat(attempts[0]).isEqualTo(3);
    }

    @Test
    @DisplayName("past the limit the conflict is final and goes on")
    void the_conflict_is_final_past_the_limit() {
        int[] attempts = new int[1];

        assertThatThrownBy(() -> link.around(
                Scenarios.allOrNothing(input -> input),
                losingTimes(3, attempts)))
                .isInstanceOf(VersionConflict.class);
        assertThat(attempts[0]).isEqualTo(3);
    }

    @Test
    @DisplayName("a StepByStep never runs again from here: its first steps may have committed")
    void step_by_step_is_not_run_again() {
        int[] attempts = new int[1];

        assertThatThrownBy(() -> link.around(
                Scenarios.stepByStep(input -> input),
                losingTimes(1, attempts)))
                .isInstanceOf(VersionConflict.class);
        assertThat(attempts[0]).isEqualTo(1);
    }

    @Test
    @DisplayName("any other failure is not a race and is not run again")
    void other_failures_are_not_run_again() {
        int[] attempts = new int[1];

        assertThatThrownBy(() -> link.around(
                Scenarios.allOrNothing(input -> input),
                () -> {
                    attempts[0]++;
                    throw new IllegalStateException("not a race");
                }))
                .isInstanceOf(IllegalStateException.class);
        assertThat(attempts[0]).isEqualTo(1);
    }

    @Test
    @DisplayName("a limit below one attempt refuses to build")
    void a_limit_below_one_is_refused() {
        assertThatThrownBy(() -> new ConflictRetryLink(0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static Supplier<String> losingTimes(int losses, int[] attempts) {
        return () -> {
            attempts[0]++;
            if (attempts[0] <= losses) {
                throw new VersionConflict("the meme changed under attempt " + attempts[0]);
            }
            return "won on attempt " + attempts[0];
        };
    }
}
