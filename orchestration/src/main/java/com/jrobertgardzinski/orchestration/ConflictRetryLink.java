package com.jrobertgardzinski.orchestration;

import java.util.function.Supplier;

/**
 * Runs an {@link AllOrNothing} again when it lost a race ({@link VersionConflict}), up to a limit.
 *
 * <p>Safe for {@code AllOrNothing} only: it has no effects beyond the database, so the rolled-back
 * attempt left nothing behind. It sits OUTSIDE the transaction link, so every attempt is a fresh
 * transaction. A {@link StepByStep} is never run again from here (its first steps may have
 * committed), and a {@link ReadOnly} has no write to lose a race with.
 */
final class ConflictRetryLink implements Link {

    private final int attempts;

    ConflictRetryLink(int attempts) {
        if (attempts < 1) {
            throw new IllegalArgumentException("a scenario runs at least once, not " + attempts + " times");
        }
        this.attempts = attempts;
    }

    @Override
    public <R> R around(Orchestration<?, ?> orchestration, Supplier<R> rest) {
        if (!(orchestration instanceof AllOrNothing<?, ?>)) {
            return rest.get();
        }
        for (int attempt = 1; ; attempt++) {
            try {
                return rest.get();
            } catch (VersionConflict conflict) {
                if (attempt == attempts) {
                    throw conflict;
                }
            }
        }
    }
}
