package com.jrobertgardzinski.security.orchestration.authorization;

import com.jrobertgardzinski.orchestration.ReadOnly;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.security.usecase.mfa.MfaCompliance;

import java.util.function.Supplier;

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
            Supplier<Caller> callerCandidate) {
    }

    public sealed interface Result {

        record MeetsFloor() implements Result {}

        record BelowFloor() implements Result {}

        /** The caller could not be read: there is nobody to act for. */
        record UnreadableCaller() implements Result {}
    }

    @Override
    protected Result execute(Input input) {

        Caller caller;
        try {
            caller = input.callerCandidate().get();
        } catch (IllegalArgumentException unreadable) {
            return new Result.UnreadableCaller();
        }

        if (
                !mfaCompliance.isCompliant(caller.email())
        ) {
            return new Result.BelowFloor();
        }

        return new Result.MeetsFloor();
    }
}
