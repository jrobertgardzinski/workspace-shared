package com.jrobertgardzinski.security.usecase.mfa;

import com.jrobertgardzinski.security.domain.entity.EnrolledFactor;

/**
 * Remembers which TOTP time-step an enrolment has already been signed in with, so that one code
 * works ONCE.
 *
 * <p>A TOTP code is valid for its 30-second step and, for skew, one step either side — and nothing
 * recorded that a code had been used, so the same six digits kept working for up to a minute and a
 * half. That is the difference between a possession factor and a shouted password: anyone who sees
 * the code (over a shoulder, in a phishing relay, in a screenshot) has the rest of the window to
 * use it, beside the owner rather than instead of them.
 *
 * <p>It was in memory at first, like the other short-lived MFA state, on the reasoning that a
 * restart re-opens a window much smaller than the one this closes. A second instance re-opens it
 * for good, though, and a sign-in rolled back after its code was accepted kept the step spent, so
 * the production adapter is a table.
 */
public interface SpentTotpSteps {

    /**
     * Claim a step for this enrolment: {@code true} the first time, {@code false} for that step and
     * every earlier one afterwards.
     */
    boolean claim(EnrolledFactor enrolment, long step);
}
