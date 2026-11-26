package com.jrobertgardzinski.security.usecase.settings;

import com.jrobertgardzinski.config.Configuration;
import com.jrobertgardzinski.config.LiveKey;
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

/**
 * The live rules as an administrator reads them: what is in force under each key, the level of
 * the ladder that answered, and what was refused on the way. This is how an admin learns that a
 * row written at the database console is not the value the system uses.
 */
public class ListSettings {

    /** The password policy's rules, in the order its report lists them. */
    private static final List<String> PASSWORD_POLICY_KEYS = List.of(
            MinLength.KEY,
            SpecialChars.KEY,
            RequiresUppercase.KEY,
            RequiresLowercase.KEY,
            RequiresDigit.KEY);

    private final Configuration configuration;
    private final RequireRole requireRole;

    public ListSettings(
                    Configuration configuration,
                    RequireRole requireRole) {
        this.configuration = configuration;
        this.requireRole = requireRole;
    }

    public sealed interface Result {

        /** In the order the rules were declared, or the order a report lists them. */
        record Settings(List<LiveKey> liveKeys) implements Result {}

        record NotAnAdmin() implements Result {}
    }

    /** Every rule declared live. */
    public Result execute(Caller caller) {

        try {
            requireRole.check(caller, Role.ADMIN);
        } catch (RequireRole.NotAUser | RequireRole.NotAModerator | RequireRole.NotAnAdmin notAnAdmin) {
            return new Result.NotAnAdmin();
        }

        return new Result.Settings(
                List.copyOf(configuration.liveKeys().values()));
    }

    /** The password policy in force: every rule of it under its key. */
    public Result passwordPolicy(Caller caller) {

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
