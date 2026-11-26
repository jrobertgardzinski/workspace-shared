package com.jrobertgardzinski.security.usecase.mfa;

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
public class ResetFactors {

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

    public sealed interface Result {

        /** Every factor of the account is gone. */
        record FactorsReset() implements Result {}

        record NotAnAdmin() implements Result {}

        /** Not an address the domain can construct. */
        record InvalidEmail() implements Result {}

        /** The caller has not just re-proved themselves for this action. */
        record StepUpRequired(StepUpAction action) implements Result {}
    }

    /** {@code accessToken} is the bearer token as sent, or null when there was none. */
    public Result execute(Caller caller, String accessToken, Supplier<Email> userCandidate) {

        try {
            requireRole.check(caller, Role.ADMIN);
        } catch (RequireRole.NotAUser | RequireRole.NotAModerator | RequireRole.NotAnAdmin notAnAdmin) {
            return new Result.NotAnAdmin();
        }

        // read BEFORE the elevation is spent: an address that is not one must not cost it
        Email user;
        try {
            user = userCandidate.get();
        } catch (InvalidEmailException invalid) {
            return new Result.InvalidEmail();
        }

        // stripping somebody's second factor is exactly what a thief of an admin session would do
        if (
                accessToken == null ||
                !sessionElevation.consume(accessToken, StepUpAction.ADMIN_RESET)
        ) {
            return new Result.StepUpRequired(
                    StepUpAction.ADMIN_RESET);
        }

        enrolledFactorRepository.removeAll(user);

        return new Result.FactorsReset();
    }
}
