package com.jrobertgardzinski.orchestration;

import com.jrobertgardzinski.orchestration.ResumableSteps.CannotContinue;
import com.jrobertgardzinski.orchestration.ResumableSteps.Ending;
import com.jrobertgardzinski.orchestration.ResumableSteps.Step;
import com.jrobertgardzinski.orchestration.listener.OrchestrationListener;
import com.jrobertgardzinski.orchestration.once.Inbox;
import com.jrobertgardzinski.orchestration.once.Progress;
import com.jrobertgardzinski.orchestration.transaction.VersionConflict;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ResumableStepsTest {

    private final RecordingTransactions transactions = new RecordingTransactions();
    private final RecordingProgress progress = new RecordingProgress();
    private final List<String> done = new ArrayList<>();
    private final List<OrchestrationListener.Run> runs = new ArrayList<>();
    private final OrchestrationRunner runner = new OrchestrationRunner(transactions, runs::add, Inbox.NONE);

    @Test
    @DisplayName("without memory: every step in a transaction of its own, in order")
    void every_step_commits_alone() {
        Ending ending = runner.run(threeSteps(Map.of()), "cat");

        assertThat(ending).isEqualTo(new Ending.Completed());
        assertThat(done).containsExactly("1 cat", "2 cat", "3 cat");
        assertThat(transactions.log).containsExactly("begin", "commit", "begin", "commit", "begin", "commit");
        assertThat(progress.moves).as("no memory, nothing saved").isEmpty();
    }

    @Test
    @DisplayName("a step that cannot go on rolls back, and the ones before it are taken back, the last first")
    void a_step_that_cannot_go_on_takes_the_process_back() {
        Ending ending = runner.run(threeSteps(Map.of(3, "out of stock")), "cat");

        assertThat(ending).isEqualTo(new Ending.Undone());
        assertThat(done).containsExactly("1 cat", "2 cat", "undo 2 cat", "undo 1 cat");
        assertThat(transactions.log).containsExactly(
                "begin", "commit", "begin", "commit",
                "begin", "rollback",
                "begin", "commit", "begin", "commit");
    }

    @Test
    @DisplayName("once per message: the progress moves inside every step's transaction")
    void the_progress_moves_with_the_step() {
        runner.runOnce("m-1", threeSteps(Map.of()), "cat");

        assertThat(progress.moves).containsExactly(
                "0>1 in a transaction", "1>2 in a transaction", "2>3 in a transaction");
    }

    @Test
    @DisplayName("once per message: a finished process is a duplicate, and no step runs again")
    void a_finished_process_is_a_duplicate() {
        ResumableSteps<String> steps = threeSteps(Map.of());
        runner.runOnce("m-1", steps, "cat");
        done.clear();

        OrchestrationRunner.Delivery<Ending> again = runner.runOnce("m-1", steps, "cat");

        assertThat(again).isEqualTo(new OrchestrationRunner.Delivery.Duplicate<>());
        assertThat(done).isEmpty();
        assertThat(runs).extracting(OrchestrationListener.Run::kind, OrchestrationListener.Run::result)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("ResumableSteps", "Completed"),
                        org.assertj.core.groups.Tuple.tuple("ResumableSteps", "Duplicate"));
    }

    @Test
    @DisplayName("once per message: after a crash the next delivery goes on from the step that did not commit")
    void a_redelivery_goes_on_where_the_crash_stopped() {
        boolean[] crash = {true};
        ResumableSteps<String> steps = steps(
                step("1", null),
                new Step<>() {
                    @Override
                    public void execute(String input) {
                        if (crash[0]) {
                            crash[0] = false;
                            throw new IllegalStateException("the database went away");
                        }
                        done.add("2 " + input);
                    }

                    @Override
                    public void compensate(String input) {
                        done.add("undo 2 " + input);
                    }
                },
                step("3", null));

        assertThatThrownBy(() -> runner.runOnce("m-1", steps, "cat")).isInstanceOf(IllegalStateException.class);
        OrchestrationRunner.Delivery<Ending> redelivered = runner.runOnce("m-1", steps, "cat");

        assertThat(redelivered).isEqualTo(new OrchestrationRunner.Delivery.Handled<>(new Ending.Completed()));
        assertThat(done).as("step 1 committed before the crash, so it is not done again")
                .containsExactly("1 cat", "2 cat", "3 cat");
    }

    @Test
    @DisplayName("once per message: a taking-back cut short by a crash goes on taking back on the next delivery")
    void a_redelivery_goes_on_taking_back() {
        boolean[] crash = {true};
        ResumableSteps<String> steps = steps(
                step("1", null),
                new Step<>() {
                    @Override
                    public void execute(String input) {
                        done.add("2 " + input);
                    }

                    @Override
                    public void compensate(String input) {
                        if (crash[0]) {
                            crash[0] = false;
                            throw new IllegalStateException("the database went away");
                        }
                        done.add("undo 2 " + input);
                    }
                },
                step("3", "out of stock"));

        assertThatThrownBy(() -> runner.runOnce("m-1", steps, "cat")).isInstanceOf(IllegalStateException.class);
        OrchestrationRunner.Delivery<Ending> redelivered = runner.runOnce("m-1", steps, "cat");

        assertThat(redelivered).isEqualTo(new OrchestrationRunner.Delivery.Handled<>(new Ending.Undone()));
        assertThat(done).containsExactly("1 cat", "2 cat", "undo 2 cat", "undo 1 cat");
        assertThat(runner.runOnce("m-1", steps, "cat")).isEqualTo(new OrchestrationRunner.Delivery.Duplicate<>());
    }

    @Test
    @DisplayName("once per message: the first step that cannot go on still finishes the process")
    void a_first_step_that_cannot_go_on_finishes_the_process() {
        ResumableSteps<String> steps = threeSteps(Map.of(1, "out of stock"));

        OrchestrationRunner.Delivery<Ending> first = runner.runOnce("m-1", steps, "cat");

        assertThat(first).isEqualTo(new OrchestrationRunner.Delivery.Handled<>(new Ending.Undone()));
        assertThat(done).isEmpty();
        assertThat(runner.runOnce("m-1", steps, "cat")).isEqualTo(new OrchestrationRunner.Delivery.Duplicate<>());
    }

    @Test
    @DisplayName("one message, two scenarios: each keeps its own process")
    void two_scenarios_of_one_message_keep_their_own_processes() {
        runner.runOnce("m-1", threeSteps(Map.of()), "cat");

        OrchestrationRunner.Delivery<Ending> other = runner.runOnce("m-1", new OtherSteps(), "cat");

        assertThat(other).isEqualTo(new OrchestrationRunner.Delivery.Handled<>(new Ending.Completed()));
    }

    private ResumableSteps<String> threeSteps(Map<Integer, String> cannotContinue) {
        return steps(
                step("1", cannotContinue.get(1)),
                step("2", cannotContinue.get(2)),
                step("3", cannotContinue.get(3)));
    }

    private Step<String> step(String name, String cannotContinue) {
        return new Step<>() {
            @Override
            public void execute(String input) throws CannotContinue {
                if (cannotContinue != null) {
                    throw new CannotContinue(cannotContinue);
                }
                done.add(name + " " + input);
            }

            @Override
            public void compensate(String input) {
                done.add("undo " + name + " " + input);
            }
        };
    }

    @SafeVarargs
    private ResumableSteps<String> steps(Step<String>... steps) {
        return new ResumableSteps<>(transactions, progress) {
            @Override
            protected List<Step<String>> steps() {
                return List.of(steps);
            }
        };
    }

    private final class OtherSteps extends ResumableSteps<String> {

        OtherSteps() {
            super(transactions, progress);
        }

        @Override
        protected List<Step<String>> steps() {
            return List.of(step("other", null));
        }
    }

    /** Remembers every process in a map, and writes down every move and whether a transaction held it. */
    private final class RecordingProgress implements Progress {

        final List<String> moves = new ArrayList<>();
        private final Map<String, Position> positions = new HashMap<>();

        @Override
        public Position of(String process) {
            return positions.getOrDefault(process, Position.START);
        }

        @Override
        public void move(String process, Position from, Position to) {
            if (!of(process).equals(from)) {
                throw new VersionConflict(process + " is no longer at " + from);
            }
            positions.put(process, to);
            if (!to.undoing()) {
                moves.add(from.standing() + ">" + to.standing() + (transactions.open() ? " in a transaction" : " alone"));
            }
        }
    }
}
