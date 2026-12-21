package com.jrobertgardzinski.security.orchestration.settings;

import com.jrobertgardzinski.security.domain.vo.token.AccessToken;
import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.security.usecase.settings.StoreSetting;
import com.jrobertgardzinski.password.config.MinLength;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.security.domain.vo.Role;
import com.jrobertgardzinski.security.domain.vo.StepUpAction;
import com.jrobertgardzinski.security.usecase.mfa.SessionElevation;
import com.jrobertgardzinski.security.usecase.roles.RequireRole;

import java.util.function.Supplier;

/**
 * The password policy's minimum length, set by name: the one rule with a lever of its own. The
 * rule's gate still has the last word on the length; this only finds the rule and the number.
 */
public final class SetPasswordMinLength
        extends AllOrNothing<SetPasswordMinLength.Input, SetPasswordMinLength.Result> {

    private final StoreSetting storeSetting;
    private final RequireRole requireRole;
    private final SessionElevation sessionElevation;

    public SetPasswordMinLength(
                    StoreSetting storeSetting,
                    RequireRole requireRole,
                    SessionElevation sessionElevation) {
        this.storeSetting = storeSetting;
        this.requireRole = requireRole;
        this.sessionElevation = sessionElevation;
    }

    public record Input(
            Supplier<Caller> callerCandidate,
            Supplier<AccessToken> accessTokenCandidate,
            Supplier<Integer> lengthCandidate) {
    }

    public sealed interface Result {

        /** The minimum length as it is now held. */
        record Accepted(Object value) implements Result {}

        /** The rule's own gate refused the length, in its words; nothing was written. */
        record Refused(String reason) implements Result {}

        record NotANumber() implements Result {}

        record NotAnAdmin() implements Result {}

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

        // read BEFORE the elevation is spent: something that is not a number must not cost it
        int requested;
        try {
            requested = input.lengthCandidate().get();
        } catch (IllegalArgumentException notANumber) {
            return new Result.NotANumber();
        }

        // the floor binds every future password in the estate
        if (
                !sessionElevation.consume(input.accessTokenCandidate(), StepUpAction.ADMIN_SETTINGS)
        ) {
            return new Result.StepUpRequired(
                    StepUpAction.ADMIN_SETTINGS);
        }

        Object held;
        try {
            held = storeSetting.execute(
                    MinLength.KEY,
                    Integer.toString(requested));
        } catch (StoreSetting.UnknownKey unknownKey) {
            // this lever names its key itself, so an unknown one is still the caller's refusal
            return new Result.Refused(
                    unknownKey.reason());
        } catch (StoreSetting.Refused refused) {
            return new Result.Refused(
                    refused.reason());
        }

        return new Result.Accepted(held);
    }
}
