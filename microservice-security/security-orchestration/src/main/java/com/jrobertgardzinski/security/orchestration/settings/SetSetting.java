package com.jrobertgardzinski.security.orchestration.settings;

import com.jrobertgardzinski.security.domain.vo.token.AccessToken;
import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.security.usecase.settings.StoreSetting;
import com.jrobertgardzinski.security.usecase.roles.RequireRole;
import com.jrobertgardzinski.security.usecase.mfa.SessionElevation;
import com.jrobertgardzinski.security.domain.vo.StepUpAction;
import com.jrobertgardzinski.security.domain.vo.Role;
import com.jrobertgardzinski.security.domain.vo.Caller;

import java.util.Optional;
import java.util.function.Supplier;

/**
 * An ADMIN's decision on any live rule, made while the system runs: the key names the rule, the
 * text is what the rule is told. There is no code per rule here - the catalogue supplies the
 * rule's own parser and gate, the same ones the ladder reads a row with, so a value the rule
 * would refuse on the way in is refused at the door and nothing is written, and a key nobody
 * declared cannot be written at all. What is written is the value in its canonical text, under
 * the rule's own key, the one the ladder reads.
 */
public final class SetSetting
        extends AllOrNothing<SetSetting.Input, SetSetting.Result> {

    private final StoreSetting storeSetting;
    private final RequireRole requireRole;
    private final SessionElevation sessionElevation;

    public SetSetting(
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
            String key,
            Optional<String> text) {
    }

    public sealed interface Result {

        /** The rule's value as held. */
        record Accepted(Object value) implements Result {}

        /** The gate's words. */
        record Refused(String reason) implements Result {}

        record UnknownKey(String reason) implements Result {}

        /** The request told the rule nothing. */
        record NoValue() implements Result {}

        record NotAnAdmin() implements Result {}

        /** The caller has not just re-proved themselves for this action. */
        record StepUpRequired(StepUpAction action) implements Result {}

        /** The caller could not be read: there is nobody to act for. */
        record UnreadableCaller() implements Result {}
    }

    /**
     * A rule told a value by an administrator, by its key. {@code text} is the text of what the
     * request carried, when it carried any; {@code accessToken} is the bearer token as sent;
     * building it throws when there was none. What passes both gates goes on to the rule itself
     * ({@link StoreSetting}).
     */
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

        // said BEFORE the elevation is spent: a request with nothing in it must not cost it
        if (
                input.text().isEmpty()
        ) {
            return new Result.NoValue();
        }

        // a rule binds every future decision under it, so every write takes a fresh step-up
        if (
                !sessionElevation.consume(input.accessTokenCandidate(), StepUpAction.ADMIN_SETTINGS)
        ) {
            return new Result.StepUpRequired(
                    StepUpAction.ADMIN_SETTINGS);
        }

        Object held;
        try {
            held = storeSetting.execute(input.key(), input.text().get());
        } catch (StoreSetting.UnknownKey unknownKey) {
            return new Result.UnknownKey(
                    unknownKey.reason());
        } catch (StoreSetting.Refused refused) {
            return new Result.Refused(
                    refused.reason());
        }

        return new Result.Accepted(held);
    }
}
