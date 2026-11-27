package com.jrobertgardzinski.security.orchestration.settings;

import com.jrobertgardzinski.orchestration.ReadOnly;
import com.jrobertgardzinski.config.Configuration;
import com.jrobertgardzinski.config.LiveKey;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.security.domain.vo.Role;
import com.jrobertgardzinski.security.usecase.roles.RequireRole;

import java.util.List;
import java.util.function.Supplier;

/**
 * The live rules as an administrator reads them: what is in force under each key, the level of
 * the ladder that answered, and what was refused on the way. This is how an admin learns that a
 * row written at the database console is not the value the system uses.
 */
public final class ListSettings
        extends ReadOnly<ListSettings.Input, ListSettings.Result> {

    private final Configuration configuration;
    private final RequireRole requireRole;

    public ListSettings(
                    Configuration configuration,
                    RequireRole requireRole) {
        this.configuration = configuration;
        this.requireRole = requireRole;
    }

    public record Input(
            Supplier<Caller> callerCandidate) {
    }

    public sealed interface Result {

        /** In the order the rules were declared. */
        record Settings(List<LiveKey> liveKeys) implements Result {}

        record NotAnAdmin() implements Result {}

        /** The caller could not be read: there is nobody to act for. */
        record UnreadableCaller() implements Result {}
    }

    /** Every rule declared live. */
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
                List.copyOf(configuration.liveKeys().values()));
    }
}
