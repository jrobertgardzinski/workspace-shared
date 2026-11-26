package com.jrobertgardzinski.orchestration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class InboxLinkTest {

    private final Set<String> noted = new HashSet<>();
    private final Inbox inbox = noted::add;

    @Test
    @DisplayName("the first delivery of a message runs the step and hands on its answer")
    void the_first_delivery_runs_the_step() {
        OrchestrationRunner.Delivery<String> delivery =
                new InboxLink(inbox, "message-1").around(() -> "moderated");

        assertThat(delivery).isEqualTo(new OrchestrationRunner.Delivery.Handled<>("moderated"));
    }

    @Test
    @DisplayName("the second delivery of the same message is skipped without running the step")
    void the_second_delivery_is_skipped() {
        int[] runs = new int[1];
        new InboxLink(inbox, "message-1").around(() -> runs[0]++);

        OrchestrationRunner.Delivery<Integer> again =
                new InboxLink(inbox, "message-1").around(() -> runs[0]++);

        assertThat(again).isEqualTo(new OrchestrationRunner.Delivery.Duplicate<Integer>());
        assertThat(runs[0]).isEqualTo(1);
    }
}
