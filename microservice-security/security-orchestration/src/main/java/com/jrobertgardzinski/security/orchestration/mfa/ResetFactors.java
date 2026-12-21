package com.jrobertgardzinski.security.orchestration.mfa;

import com.jrobertgardzinski.security.domain.vo.token.AccessToken;
import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.security.usecase.mfa.SessionElevation;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.email.domain.InvalidEmailException;
import com.jrobertgardzinski.security.domain.repository.EnrolledFactorRepository;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.security.domain.vo.Role;
import com.jrobertgardzinski.security.domain.vo.StepUpAction;
import com.jrobertgardzinski.security.usecase.roles.RequireRole;

import java.util.function.Supplier;

/**
 * The recovery path when someone is locked out of every factor (a lost phone): an administrator
 * wipes them, so the account drops below its role floor and has to enrol again. The recovery codes
 * stay.
 */
public final class ResetFactors
        extends AllOrNothing<ResetFactors.Input, ResetFactors.Result> {

    private final EnrolledFactorRepository enrolledFactorRepository;
    private final RequireRole requireRole;
    private final SessionElevation sessionElevation;

    public ResetFactors(
                    EnrolledFactorRepository enrolledFactorRepository,
                    RequireRole requireRole,
                    SessionElevation sessionElevation) {
        this.enrolledFactorRepository = enrolledFactorRepository;
        this.requireRole = requireRole;
        this.sessionElevation = sessionElevation;
    }

    public record Input(
            Supplier<Caller> callerCandidate,
            Supplier<AccessToken> accessTokenCandidate,
            Supplier<Email> userCandidate) {
    }

    public sealed interface Result {

        /** Every factor of the account is gone. */
        record FactorsReset() implements Result {}

        record NotAnAdmin() implements Result {}

        /** Not an address the domain can construct. */
        record InvalidEmail() implements Result {}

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

        try {
            requireRole.check(caller, Role.ADMIN);
        } catch (RequireRole.NotAUser | RequireRole.NotAModerator | RequireRole.NotAnAdmin notAnAdmin) {
            return new Result.NotAnAdmin();
        }

        // read BEFORE the elevation is spent: an address that is not one must not cost it
        Email user;
        try {
            user = input.userCandidate().get();
        } catch (InvalidEmailException invalid) {
            return new Result.InvalidEmail();
        }

        // stripping somebody's second factor is exactly what a thief of an admin session would do
        if (
                !sessionElevation.consume(input.accessTokenCandidate(), StepUpAction.ADMIN_RESET)
        ) {
            return new Result.StepUpRequired(
                    StepUpAction.ADMIN_RESET);
        }

        enrolledFactorRepository.removeAll(user);

        return new Result.FactorsReset();
    }
}
