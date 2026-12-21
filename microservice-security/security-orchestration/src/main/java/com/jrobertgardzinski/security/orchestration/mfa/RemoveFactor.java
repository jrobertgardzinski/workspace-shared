package com.jrobertgardzinski.security.orchestration.mfa;

import com.jrobertgardzinski.security.domain.vo.token.AccessToken;
import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.security.usecase.mfa.MfaCompliance;
import com.jrobertgardzinski.security.usecase.mfa.SessionElevation;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.security.domain.entity.User;
import com.jrobertgardzinski.security.domain.repository.EnrolledFactorRepository;
import com.jrobertgardzinski.security.domain.repository.UserRepository;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.security.domain.vo.FactorType;
import com.jrobertgardzinski.security.domain.vo.Role;
import com.jrobertgardzinski.security.domain.vo.StepUpAction;

import java.util.Set;
import java.util.function.Supplier;

/**
 * Drops one of the caller's second factors, unless that would leave the account under the factor
 * floor its roles demand.
 */
public final class RemoveFactor
        extends AllOrNothing<RemoveFactor.Input, RemoveFactor.Result> {

    private final UserRepository userRepository;
    private final EnrolledFactorRepository enrolledFactorRepository;
    private final MfaCompliance mfaCompliance;
    private final SessionElevation sessionElevation;

    public RemoveFactor(
                    UserRepository userRepository,
                    EnrolledFactorRepository enrolledFactorRepository,
                    MfaCompliance mfaCompliance,
                    SessionElevation sessionElevation) {
        this.userRepository = userRepository;
        this.enrolledFactorRepository = enrolledFactorRepository;
        this.mfaCompliance = mfaCompliance;
        this.sessionElevation = sessionElevation;
    }

    public record Input(
            Supplier<Caller> callerCandidate,
            Supplier<AccessToken> accessTokenCandidate,
            Supplier<FactorType> typeCandidate) {
    }

    public sealed interface Result {

        record Removed() implements Result {}

        /** Without this factor the account would carry fewer than its roles demand. */
        record WouldBreakFloor() implements Result {}

        /** Missing or blank: a factor type that cannot even be constructed. */
        record UnreadableFactorType() implements Result {}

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

        Email email = caller.email();

        // read first: the gate below spends a one-shot elevation, and a factor type that cannot
        // exist must not cost it
        FactorType type;
        try {
            type = input.typeCandidate().get();
        } catch (IllegalArgumentException unreadable) {
            return new Result.UnreadableFactorType();
        }

        Set<Role> roles = userRepository.findBy(email)
                .map(User::roles)
                .orElse(Set.of(Role.USER));

        // the floor is answered BEFORE the step-up as well as after it: "you cannot do this at
        // all" is a better answer than "prove yourself again, and then you still cannot", and it
        // costs no elevation to say
        if (
                mfaCompliance.removalWouldBreakFloor(email, roles)
        ) {
            return new Result.WouldBreakFloor();
        }

        // dropping a factor weakens the account, so a stolen live session must step up to do it
        if (
                !sessionElevation.consume(input.accessTokenCandidate(), StepUpAction.REMOVE_FACTOR)
        ) {
            return new Result.StepUpRequired(
                    StepUpAction.REMOVE_FACTOR);
        }

        // and again, right before the removal. Asked only once, two removals racing each other
        // both read "one left over the floor" and both removed; asked here, the second sees what
        // the first wrote. (Two transactions that START together can still both read the old
        // count under READ COMMITTED: closing that needs the account's own lock, as the
        // brute-force guard takes one. The same shape of race, far less reachable.)
        if (
                mfaCompliance.removalWouldBreakFloor(email, roles)
        ) {
            return new Result.WouldBreakFloor();
        }

        enrolledFactorRepository.remove(email, type);

        return new Result.Removed();
    }
}
