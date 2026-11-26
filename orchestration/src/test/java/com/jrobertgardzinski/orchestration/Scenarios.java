package com.jrobertgardzinski.orchestration;

import java.util.function.Function;

/** Scenarios of every kind, each built around a lambda, for the tests of the kinds and the runner. */
final class Scenarios {

    private Scenarios() {
    }

    static <I, O> AllOrNothing<I, O> allOrNothing(Function<I, O> body) {
        return new AllOrNothing<>() {
            @Override
            protected O execute(I input) {
                return body.apply(input);
            }
        };
    }

    static <I, O> StepByStep<I, O> stepByStep(Function<I, O> body) {
        return new StepByStep<>() {
            @Override
            protected O execute(I input) {
                return body.apply(input);
            }
        };
    }

    static <I, O> ReadOnly<I, O> readOnly(Function<I, O> body) {
        return new ReadOnly<>() {
            @Override
            protected O execute(I input) {
                return body.apply(input);
            }
        };
    }

    /** A named scenario, as a service writes one: logs and metrics know it as {@code PublishMeme}. */
    static final class PublishMeme extends AllOrNothing<String, PublishMeme.Result> {

        sealed interface Result {
            record Published(String id) implements Result {
            }

            record Refused() implements Result {
            }
        }

        @Override
        protected Result execute(String title) {
            if (title.isBlank()) {
                return new Result.Refused();
            }
            return new Result.Published("meme-" + title);
        }
    }
}
