package com.jrobertgardzinski.persistence;

import com.jrobertgardzinski.security.domain.vo.StepUpAction;
import com.jrobertgardzinski.security.usecase.mfa.SessionElevation;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What BOTH {@link SessionElevation} adapters must do (see
 * {@link PendingAuthenticationRepositoryContract} for why there is a contract at all). The stores
 * here are built with a 5-minute window.
 *
 * <p>Keyed by the token AND the action (poz. 1): an elevation earned for a cheap action must never
 * unlock an expensive one. One-shot: one re-proof, one sensitive action — which is a race the moment
 * two requests carry the same elevation, so the race is part of the contract.
 */
public final class SessionElevationContract {

    public static final int WINDOW_MINUTES = 5;

    private SessionElevationContract() {
    }

    public static void anElevationIsForOneTokenOneActionAndOneUse(SessionElevation elevation) {
        String token = "access-" + UUID.randomUUID();
        String otherToken = "access-" + UUID.randomUUID();
        elevation.elevate(token, StepUpAction.ADMIN_RESET);

        assertThat(elevation.consume(token, StepUpAction.DELETE_ACCOUNT))
                .as("an admin-reset elevation must NOT satisfy delete-account").isFalse();
        assertThat(elevation.consume(otherToken, StepUpAction.ADMIN_RESET))
                .as("nor another session's admin reset").isFalse();
        assertThat(elevation.consume(token, StepUpAction.ADMIN_RESET))
                .as("it satisfies the action it was minted for, on the session it was minted for").isTrue();
        assertThat(elevation.consume(token, StepUpAction.ADMIN_RESET))
                .as("once").isFalse();
    }

    public static void anElevationLastsItsWindowAndNoLonger(SessionElevation elevation, MovableClock clock,
                                                            Runnable twinsSweep) {
        String kept = "access-" + UUID.randomUUID();
        String lapsed = "access-" + UUID.randomUUID();
        String renewed = "access-" + UUID.randomUUID();
        elevation.elevate(kept, StepUpAction.DELETE_ACCOUNT);
        elevation.elevate(lapsed, StepUpAction.DELETE_ACCOUNT);
        elevation.elevate(renewed, StepUpAction.DELETE_ACCOUNT);

        clock.advance(Duration.ofMinutes(WINDOW_MINUTES - 1));
        twinsSweep.run();
        assertThat(elevation.consume(kept, StepUpAction.DELETE_ACCOUNT)).as("inside the window").isTrue();
        elevation.elevate(renewed, StepUpAction.DELETE_ACCOUNT);   // stepped up again: a fresh window

        clock.advance(Duration.ofMinutes(2));
        twinsSweep.run();
        assertThat(elevation.consume(lapsed, StepUpAction.DELETE_ACCOUNT))
                .as("an elevation is FRESH proof; past its window it proves nothing").isFalse();
        assertThat(elevation.consume(renewed, StepUpAction.DELETE_ACCOUNT))
                .as("a second step-up starts the window again").isTrue();
    }

    /** Twenty requests carrying one elevation: one sensitive action, not twenty. */
    public static void twentyRequestsOnOneElevationSpendItOnce(SessionElevation elevation)
            throws InterruptedException {
        String token = "access-" + UUID.randomUUID();
        elevation.elevate(token, StepUpAction.DELETE_ACCOUNT);

        int winners = Racing.winnersOf(20, () -> elevation.consume(token, StepUpAction.DELETE_ACCOUNT));

        assertThat(winners).as("one re-proof buys one sensitive action").isEqualTo(1);
    }
}
