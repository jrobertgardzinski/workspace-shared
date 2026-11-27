package com.jrobertgardzinski.security.orchestration.settings;

import com.jrobertgardzinski.config.Configuration;
import com.jrobertgardzinski.config.LiveKey;
import com.jrobertgardzinski.orchestration.ReadOnly;
import com.jrobertgardzinski.password.config.MinLength;
import com.jrobertgardzinski.password.config.RequiresDigit;
import com.jrobertgardzinski.password.config.RequiresLowercase;
import com.jrobertgardzinski.password.config.RequiresUppercase;
import com.jrobertgardzinski.password.config.SpecialChars;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.security.domain.vo.Role;
import com.jrobertgardzinski.security.usecase.roles.RequireRole;

import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * The password policy in force, as an administrator reads it: every rule of it under its key, the
 * level of the ladder that answered, and what was refused on the way.
 */
public final class ListPasswordPolicy
        extends ReadOnly<ListPasswordPolicy.Input, ListPasswordPolicy.Result> {

    /** The password policy's rules, in the order its report lists them. */
    private static final List<String> PASSWORD_POLICY_KEYS = List.of(
            MinLength.KEY,
            SpecialChars.KEY,
            RequiresUppercase.KEY,
            RequiresLowercase.KEY,
            RequiresDigit.KEY);

    private final Configuration configuration;
    private final RequireRole requireRole;

    public ListPasswordPolicy(
                    Configuration configuration,
                    RequireRole requireRole) {
        this.configuration = configuration;
        this.requireRole = requireRole;
    }

    public record Input(
            Supplier<Caller> callerCandidate) {
    }

    public sealed interface Result {

        /** In the order the policy's report lists them. */
        record Settings(List<LiveKey> liveKeys) implements Result {}

        record NotAnAdmin() implements Result {}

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

        try {
            requireRole.check(caller, Role.ADMIN);
        } catch (RequireRole.NotAUser | RequireRole.NotAModerator | RequireRole.NotAnAdmin notAnAdmin) {
            return new Result.NotAnAdmin();
        }

        return new Result.Settings(
                PASSWORD_POLICY_KEYS.stream()
                        .map(configuration::liveKey)
                        .flatMap(Optional::stream)
                        .toList());
    }
}
