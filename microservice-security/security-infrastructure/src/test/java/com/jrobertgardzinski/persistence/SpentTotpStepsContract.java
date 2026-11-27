package com.jrobertgardzinski.persistence;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.security.domain.entity.EnrolledFactor;
import com.jrobertgardzinski.security.domain.vo.FactorType;
import com.jrobertgardzinski.security.usecase.mfa.SpentTotpSteps;

import java.time.Clock;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What BOTH {@link SpentTotpSteps} adapters must do (see
 * {@link PendingAuthenticationRepositoryContract} for why there is a contract at all): a TOTP code
 * works ONCE — the step it belongs to is claimed the first time and refused after, and so is every
 * earlier step.
 *
 * <p>Running this against both adapters is what found the in-memory one saying yes twice to the
 * same step. It had been the production store, and the test double in {@code TotpFactorTest}
 * ("anything at or below it is refused") described the rule it did not keep.
 */
public final class SpentTotpStepsContract {

    private static final long STEP_SECONDS = 30;

    private SpentTotpStepsContract() {
    }

    public static void aStepIsSpentOnceAndEveryEarlierOneWithIt(SpentTotpSteps steps, Clock clock) {
        EnrolledFactor mine = totpOf(PendingAuthenticationRepositoryContract.someone("totp"));
        EnrolledFactor theirs = totpOf(PendingAuthenticationRepositoryContract.someone("totp-other"));
        long now = clock.instant().getEpochSecond() / STEP_SECONDS;

        assertThat(steps.claim(mine, now)).as("the first time, the code is a proof").isTrue();
        assertThat(steps.claim(mine, now)).as("the second time, the same six digits are a replay").isFalse();
        assertThat(steps.claim(mine, now - 1)).as("and so is the code from just before it").isFalse();
        assertThat(steps.claim(theirs, now)).as("another enrolment's steps are its own").isTrue();
        assertThat(steps.claim(mine, now + 1)).as("the next step is a new code").isTrue();
        assertThat(steps.claim(mine, now + 1)).isFalse();
    }

    public static void aStepOutsideTheWindowIsNobodysLiveCode(SpentTotpSteps steps, Clock clock) {
        long now = clock.instant().getEpochSecond() / STEP_SECONDS;

        assertThat(steps.claim(totpOf(PendingAuthenticationRepositoryContract.someone("totp-past")), now - 2))
                .as("the factor looks one step either side of now, and no further").isFalse();
        assertThat(steps.claim(totpOf(PendingAuthenticationRepositoryContract.someone("totp-future")), now + 2))
                .isFalse();
    }

    /** Twenty relays of the same code at once — a phishing proxy fans out — and one of them wins. */
    public static void twentyRelaysOfOneCodeWinOnce(SpentTotpSteps steps, Clock clock) throws InterruptedException {
        EnrolledFactor mine = totpOf(PendingAuthenticationRepositoryContract.someone("totp-raced"));
        long now = clock.instant().getEpochSecond() / STEP_SECONDS;

        int winners = Racing.winnersOf(20, () -> steps.claim(mine, now));

        assertThat(winners).as("one code, one sign-in").isEqualTo(1);
    }

    private static EnrolledFactor totpOf(Email user) {
        return new EnrolledFactor(user, FactorType.TOTP, "authenticator app", 0, "JBSWY3DPEHPK3PXP");
    }
}
