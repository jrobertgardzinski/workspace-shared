package com.jrobertgardzinski.security.usecase.settings;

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
public class SetPasswordMinLength {

    private final SetSetting setSetting;
    private final RequireRole requireRole;
    private final SessionElevation sessionElevation;

    public SetPasswordMinLength(
                    SetSetting setSetting,
                    RequireRole requireRole,
                    SessionElevation sessionElevation) {
        this.setSetting = setSetting;
        this.requireRole = requireRole;
        this.sessionElevation = sessionElevation;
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
    }

    /** {@code accessToken} is the bearer token as sent, or null when there was none. */
    public Result execute(Caller caller, String accessToken, Supplier<Integer> lengthCandidate) {

        try {
            requireRole.check(caller, Role.ADMIN);
        } catch (RequireRole.NotAUser | RequireRole.NotAModerator | RequireRole.NotAnAdmin notAnAdmin) {
            return new Result.NotAnAdmin();
        }

        // read BEFORE the elevation is spent: something that is not a number must not cost it
        int requested;
        try {
            requested = lengthCandidate.get();
        } catch (IllegalArgumentException notANumber) {
            return new Result.NotANumber();
        }

        // the floor binds every future password in the estate
        if (
                accessToken == null ||
                !sessionElevation.consume(accessToken, StepUpAction.ADMIN_SETTINGS)
        ) {
            return new Result.StepUpRequired(
                    StepUpAction.ADMIN_SETTINGS);
        }

        SetSetting.Result result = setSetting.execute(
                MinLength.KEY,
                Integer.toString(requested));

        return switch (result) {
            case SetSetting.Result.Accepted accepted ->
                    new Result.Accepted(
                            accepted.value());
            case SetSetting.Result.Refused refused ->
                    new Result.Refused(
                            refused.reason());
            // this lever names its key itself, so an unknown one is still the caller's refusal
            case SetSetting.Result.UnknownKey unknownKey ->
                    new Result.Refused(
                            unknownKey.reason());
            // not reachable through the rule itself: these belong to the lever an administrator
            // pulls by key, and this one has passed both gates already
            case SetSetting.Result.NoValue noValue ->
                    new Result.NotANumber();
            case SetSetting.Result.NotAnAdmin notAnAdmin ->
                    new Result.NotAnAdmin();
            case SetSetting.Result.StepUpRequired stepUpRequired ->
                    new Result.StepUpRequired(
                            stepUpRequired.action());
        };
    }
}
