package com.jrobertgardzinski.orchestration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MetricsLinkTest {

    private final List<OrchestrationListener.Run> runs = new ArrayList<>();
    private final MetricsLink link = new MetricsLink(runs::add);

    @Test
    @DisplayName("the listener hears the scenario's name, kind, time and the variant it answered")
    void the_listener_hears_name_kind_time_and_result() {
        Scenarios.PublishMeme publishMeme = new Scenarios.PublishMeme();

        link.around(publishMeme, () -> publishMeme.execute("cat"));

        assertThat(runs).singleElement().satisfies(run -> {
            assertThat(run.orchestration()).isEqualTo("PublishMeme");
            assertThat(run.kind()).isEqualTo(Orchestration.Kind.ALL_OR_NOTHING);
            assertThat(run.took().isNegative()).isFalse();
            assertThat(run.result()).isEqualTo("Published");
            assertThat(run.failed()).isFalse();
        });
    }

    @Test
    @DisplayName("a failed run is heard with the exception's name, and the exception goes on")
    void a_failure_is_heard_and_goes_on() {
        assertThatThrownBy(() -> link.around(
                Scenarios.readOnly(input -> input),
                () -> {
                    throw new IllegalStateException("no database");
                }))
                .isInstanceOf(IllegalStateException.class);

        assertThat(runs).singleElement().satisfies(run -> {
            assertThat(run.kind()).isEqualTo(Orchestration.Kind.READ_ONLY);
            assertThat(run.result()).isEqualTo("IllegalStateException");
            assertThat(run.failed()).isTrue();
        });
    }

    @Test
    @DisplayName("a scenario that answers nothing is heard as void; a skipped message as Duplicate")
    void nothing_and_duplicates_have_names_too() {
        link.around(Scenarios.stepByStep(input -> input), () -> null);
        link.around(
                Scenarios.allOrNothing(input -> input),
                () -> new OrchestrationRunner.Delivery.Duplicate<String>());
        link.around(
                Scenarios.allOrNothing(input -> input),
                () -> new OrchestrationRunner.Delivery.Handled<>(new Scenarios.PublishMeme.Result.Refused()));

        assertThat(runs)
                .extracting(OrchestrationListener.Run::result)
                .containsExactly("void", "Duplicate", "Refused");
    }

    @Test
    @DisplayName("a listener that throws does not change how the run ended")
    void a_broken_listener_does_not_change_the_answer() {
        MetricsLink broken = new MetricsLink(run -> {
            throw new IllegalStateException("metrics backend is down");
        });

        String answer = broken.around(Scenarios.allOrNothing(input -> input), () -> "published");

        assertThat(answer).isEqualTo("published");
    }
}
