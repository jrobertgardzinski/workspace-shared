package com.jrobertgardzinski.security.usecase.settings;

import com.jrobertgardzinski.config.ConfigValue;
import com.jrobertgardzinski.config.LiveKey;
import com.jrobertgardzinski.security.usecase.roles.RequireRole;
import com.jrobertgardzinski.security.usecase.mfa.SessionElevation;
import com.jrobertgardzinski.security.domain.vo.StepUpAction;
import com.jrobertgardzinski.security.domain.vo.Role;
import com.jrobertgardzinski.security.domain.vo.Caller;

import java.util.Optional;

/**
 * An ADMIN's decision on any live rule, made while the system runs: the key names the rule, the
 * text is what the rule is told. There is no code per rule here - the catalogue supplies the
 * rule's own parser and gate, the same ones the ladder reads a row with, so a value the rule
 * would refuse on the way in is refused at the door and nothing is written, and a key nobody
 * declared cannot be written at all. What is written is the value in its canonical text, under
 * the rule's own key, the one the ladder reads.
 */
public class SetSetting {

    private final SettingCatalog catalogue;
    private final SettingsRepository settingsRepository;
    private final RequireRole requireRole;
    private final SessionElevation sessionElevation;

    public SetSetting(
                    SettingCatalog catalogue,
                    SettingsRepository settingsRepository,
                    RequireRole requireRole,
                    SessionElevation sessionElevation) {
        this.catalogue = catalogue;
        this.settingsRepository = settingsRepository;
        this.requireRole = requireRole;
        this.sessionElevation = sessionElevation;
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
    }

    /**
     * A rule told a value by an administrator, by its key. {@code text} is the text of what the
     * request carried, or null when it carried none; {@code accessToken} is the bearer token as
     * sent, or null when there was none. What passes both gates goes on to the rule itself.
     */
    public Result execute(Caller caller, String accessToken, String key, String text) {

        try {
            requireRole.check(caller, Role.ADMIN);
        } catch (RequireRole.NotAUser | RequireRole.NotAModerator | RequireRole.NotAnAdmin notAnAdmin) {
            return new Result.NotAnAdmin();
        }

        // said BEFORE the elevation is spent: a request with nothing in it must not cost it
        if (
                text == null
        ) {
            return new Result.NoValue();
        }

        // a rule binds every future decision under it, so every write takes a fresh step-up
        if (
                accessToken == null ||
                !sessionElevation.consume(accessToken, StepUpAction.ADMIN_SETTINGS)
        ) {
            return new Result.StepUpRequired(
                    StepUpAction.ADMIN_SETTINGS);
        }

        return execute(key, text);
    }

    public Result execute(String key, String text) {

        Optional<LiveKey> liveKey = catalogue.find(key);

        if (
                liveKey.isEmpty()
        ) {
            return new Result.UnknownKey(
                    "no live rule goes by '" + key + "'");
        }

        ConfigValue<?> held;
        try {
            held = liveKey.get().holding(text);
        } catch (IllegalArgumentException refused) {
            return new Result.Refused(
                    refused.getMessage());
        }

        settingsRepository.save(
                key,
                String.valueOf(held.value()));

        return new Result.Accepted(
                held.value());
    }
}
