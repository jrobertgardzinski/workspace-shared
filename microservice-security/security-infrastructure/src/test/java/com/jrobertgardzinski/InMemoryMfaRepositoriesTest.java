package com.jrobertgardzinski;

import com.jrobertgardzinski.persistence.EnrolmentChallengeRepositoryContract;
import com.jrobertgardzinski.persistence.MovableClock;
import com.jrobertgardzinski.persistence.PendingAuthenticationRepositoryContract;
import com.jrobertgardzinski.persistence.SessionElevationContract;
import com.jrobertgardzinski.persistence.SpentTotpStepsContract;
import com.jrobertgardzinski.persistence.StepUpRepositoryContract;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The five in-memory MFA twins answer the same contracts as their tables — see
 * {@code JdbcMfaRepositoriesTest} for the other run, and the contracts for what each one pins.
 * Where a contract checks a deadline, the twin's own sweeper is what it is handed: the table
 * decides on read, the twin when it sweeps, and both must end in "as good as absent".
 */
class InMemoryMfaRepositoriesTest {

    private final MovableClock clock = new MovableClock();
    private final InMemoryEnrolledFactorRepository factors = new InMemoryEnrolledFactorRepository();

    @Test
    @DisplayName("a sign-in in flight comes back as it was opened")
    void pending_round_trip() {
        PendingAuthenticationRepositoryContract.aChainComesBackAsItWasOpened(
                new InMemoryPendingAuthenticationRepository(clock), factors, clock);
        PendingAuthenticationRepositoryContract.aChainWithNoSourceAndNoChallengeStaysThatWay(
                new InMemoryPendingAuthenticationRepository(clock), factors, clock);
    }

    @Test
    @DisplayName("a sign-in's chain is changed in place and a closed ticket is gone")
    void pending_changes() {
        PendingAuthenticationRepositoryContract.aChangeIsWrittenBackAndAClosedTicketIsGone(
                new InMemoryPendingAuthenticationRepository(clock), factors, clock);
    }

    @Test
    @DisplayName("a sign-in past its window is as good as absent")
    void pending_expiry() {
        InMemoryPendingAuthenticationRepository store = new InMemoryPendingAuthenticationRepository(clock);
        PendingAuthenticationRepositoryContract.aTicketPastItsWindowIsAsGoodAsAbsent(
                store, factors, clock, store::evictExpired);
    }

    @Test
    @DisplayName("twenty proofs at once spend twenty of a sign-in's attempts")
    void pending_race() throws InterruptedException {
        PendingAuthenticationRepositoryContract.twentyProofsAtOnceSpendTwentyAttempts(
                new InMemoryPendingAuthenticationRepository(clock), factors, clock);
    }

    @Test
    @DisplayName("a step-up keeps its session and its action through every change of its chain")
    void step_up() {
        StepUpRepositoryContract.aStepUpComesBackWithItsSessionAndItsAction(
                new InMemoryStepUpRepository(clock), factors, clock);
        StepUpRepositoryContract.theChainChangesAndTheSessionStays(
                new InMemoryStepUpRepository(clock), factors, clock);
    }

    @Test
    @DisplayName("a step-up past its window is as good as absent")
    void step_up_expiry() {
        InMemoryStepUpRepository store = new InMemoryStepUpRepository(clock);
        StepUpRepositoryContract.aStepUpPastItsWindowIsAsGoodAsAbsent(store, factors, clock, store::evictExpired);
    }

    @Test
    @DisplayName("twenty proofs at once spend twenty of a step-up's attempts")
    void step_up_race() throws InterruptedException {
        StepUpRepositoryContract.twentyProofsAtOnceSpendTwentyAttempts(new InMemoryStepUpRepository(clock), factors, clock);
    }

    @Test
    @DisplayName("a half-finished enrolment is kept per user and factor type")
    void enrolment() {
        EnrolmentChallengeRepositoryContract.anEnrolmentIsKeptPerUserAndFactorType(
                new InMemoryEnrolmentChallengeRepository(clock, EnrolmentChallengeRepositoryContract.WINDOW_MINUTES),
                clock);
    }

    @Test
    @DisplayName("an enrolment past its deadline is as good as absent")
    void enrolment_expiry() {
        InMemoryEnrolmentChallengeRepository store = new InMemoryEnrolmentChallengeRepository(
                clock, EnrolmentChallengeRepositoryContract.WINDOW_MINUTES);
        EnrolmentChallengeRepositoryContract.anEnrolmentPastItsDeadlineIsAsGoodAsAbsent(
                store, clock, store::evictAbandoned);
    }

    @Test
    @DisplayName("an elevation is for one token, one action and one use")
    void elevation() {
        SessionElevationContract.anElevationIsForOneTokenOneActionAndOneUse(
                new InMemorySessionElevation(clock, SessionElevationContract.WINDOW_MINUTES));
    }

    @Test
    @DisplayName("an elevation lasts its window and no longer")
    void elevation_expiry() {
        InMemorySessionElevation elevation = new InMemorySessionElevation(clock, SessionElevationContract.WINDOW_MINUTES);
        SessionElevationContract.anElevationLastsItsWindowAndNoLonger(elevation, clock, elevation::evictExpired);
    }

    @Test
    @DisplayName("twenty requests carrying one elevation spend it once")
    void elevation_race() throws InterruptedException {
        SessionElevationContract.twentyRequestsOnOneElevationSpendItOnce(
                new InMemorySessionElevation(clock, SessionElevationContract.WINDOW_MINUTES));
    }

    @Test
    @DisplayName("a TOTP step is spent once, and every earlier one with it")
    void spent_steps() {
        SpentTotpStepsContract.aStepIsSpentOnceAndEveryEarlierOneWithIt(new InMemorySpentTotpSteps(clock), clock);
        SpentTotpStepsContract.aStepOutsideTheWindowIsNobodysLiveCode(new InMemorySpentTotpSteps(clock), clock);
    }

    @Test
    @DisplayName("twenty relays of one TOTP code win once")
    void spent_steps_race() throws InterruptedException {
        SpentTotpStepsContract.twentyRelaysOfOneCodeWinOnce(new InMemorySpentTotpSteps(clock), clock);
    }
}
