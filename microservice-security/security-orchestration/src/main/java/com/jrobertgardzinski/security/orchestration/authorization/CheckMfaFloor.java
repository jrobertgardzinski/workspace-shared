package com.jrobertgardzinski.security.orchestration.authorization;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.orchestration.ReadOnly;
import com.jrobertgardzinski.security.usecase.mfa.MfaCompliance;

/**
 * Whether an account carries as many factors as its roles demand. An account under its floor has
 * a real session, boxed to becoming compliant: which doors stay open to it is the edge's to say,
 * because doors are paths.
 */
public final class CheckMfaFloor
        extends ReadOnly<CheckMfaFloor.Input, CheckMfaFloor.Result> {

    private final MfaCompliance mfaCompliance;

    public CheckMfaFloor(MfaCompliance mfaCompliance) {
        this.mfaCompliance = mfaCompliance;
    }

    public record Input(
            Email email) {
    }

    public sealed interface Result {

        record MeetsFloor() implements Result {}

        record BelowFloor() implements Result {}
    }

    @Override
    protected Result execute(Input input) {

        if (
                !mfaCompliance.isCompliant(input.email())
        ) {
            return new Result.BelowFloor();
        }

        return new Result.MeetsFloor();
    }
}
