package com.jrobertgardzinski.security.orchestration.identity;

import com.jrobertgardzinski.orchestration.ReadOnly;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.security.domain.repository.UserRepository;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.security.domain.vo.Role;
import com.jrobertgardzinski.security.usecase.mfa.MfaCompliance;
import com.jrobertgardzinski.security.usecase.roles.RequireRole;

import java.util.function.Supplier;
import java.util.Set;

/**
 * The caller as other services and the UI see them: who they are, what they may do, and how they
 * stand against the factor floor of their roles, so a consumer can nudge an under-protected
 * privileged account.
 */
public final class DescribeCaller
        extends ReadOnly<DescribeCaller.Input, DescribeCaller.Result> {

    private final UserRepository userRepository;
    private final RequireRole requireRole;
    private final MfaCompliance mfaCompliance;

    public DescribeCaller(
                    UserRepository userRepository,
                    RequireRole requireRole,
                    MfaCompliance mfaCompliance) {
        this.userRepository = userRepository;
        this.requireRole = requireRole;
        this.mfaCompliance = mfaCompliance;
    }

    public record Input(
            Supplier<Caller> callerCandidate) {
    }

    public sealed interface Result {

        record Profile(
                UserId id,
                Email email,
                Set<Role> roles,
                boolean mfaCompliant,
                int requiredFactors,
                int haveFactors) implements Result {}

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

        Email email = caller.email();

        // rolesInForce, not the persisted grants: a BOOTSTRAP ADMIN holds ADMIN by configuration and
        // has no row saying so. Reading the row alone told such an administrator they were a plain
        // USER — here and in the JWT — while /admin/** let them in, so every consumer that gates on
        // this answer disagreed with the service that issued it.
        Set<Role> roles = requireRole.rolesInForce(email);

        return new Result.Profile(
                userRepository.findBy(email).orElseThrow().id(),
                email,
                roles,
                mfaCompliance.isCompliant(email, roles),
                mfaCompliance.requiredFactors(roles),
                mfaCompliance.effectiveFactorCount(email));
    }
}
