package com.jrobertgardzinski.security.orchestration.mfa;

import com.jrobertgardzinski.security.domain.vo.token.AccessToken;
import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.security.usecase.mfa.MintRecoveryCodes;
import com.jrobertgardzinski.security.usecase.mfa.SessionElevation;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.security.domain.vo.StepUpAction;

import java.util.List;
import java.util.function.Supplier;

/**
 * A fresh batch of recovery codes, as a signed-in person asks for it: behind a fresh step-up,
 * because recovery codes are spare keys. The codes themselves are minted by
 * {@link MintRecoveryCodes}; a new batch invalidates the old one.
 */
public final class GenerateRecoveryCodes
        extends AllOrNothing<GenerateRecoveryCodes.Input, GenerateRecoveryCodes.Result> {

    private final MintRecoveryCodes mintRecoveryCodes;
    private final SessionElevation sessionElevation;

    public GenerateRecoveryCodes(
                    MintRecoveryCodes mintRecoveryCodes,
                    SessionElevation sessionElevation) {
        this.mintRecoveryCodes = mintRecoveryCodes;
        this.sessionElevation = sessionElevation;
    }

    public record Input(
            Supplier<Caller> callerCandidate,
            Supplier<AccessToken> accessTokenCandidate) {
    }

    public sealed interface Result {

        /** The plain codes, shown once. */
        record Generated(List<String> codes) implements Result {}

        /** The caller has not just re-proved themselves for this action. */
        record StepUpRequired(StepUpAction action) implements Result {}

        /** The caller could not be read: there is nobody to act for. */
        record UnreadableCaller() implements Result {}
    }

    /** {@code accessToken} is the bearer token as sent; building it throws when there was none. */
    @Override
    protected Result execute(Input input) {

        Caller caller;
        try {
            caller = input.callerCandidate().get();
        } catch (IllegalArgumentException unreadable) {
            return new Result.UnreadableCaller();
        }

        // recovery codes are spare keys: shown once, and each one signs in when a factor is out of
        // reach. A merely-live session must not be able to mint itself a set and keep them.
        if (
                !sessionElevation.consume(input.accessTokenCandidate(), StepUpAction.GENERATE_RECOVERY_CODES)
        ) {
            return new Result.StepUpRequired(
                    StepUpAction.GENERATE_RECOVERY_CODES);
        }

        return new Result.Generated(
                mintRecoveryCodes.execute(caller.email()));
    }
}
