package com.jrobertgardzinski.security.usecase.settings;

import com.jrobertgardzinski.config.ConfigValue;
import com.jrobertgardzinski.config.LiveKey;

import java.util.Optional;

/**
 * A live rule told a value by its key, through the rule's own gate: the rule has the last word on
 * what it takes, and only what it holds is written, in its canonical text. Who may tell a rule
 * anything, and what proof they must bring, is the scenario's to ask before this.
 */
public class StoreSetting {

    private final SettingCatalog catalogue;
    private final SettingsRepository settingsRepository;

    public StoreSetting(
                    SettingCatalog catalogue,
                    SettingsRepository settingsRepository) {
        this.catalogue = catalogue;
        this.settingsRepository = settingsRepository;
    }

    /** No live rule goes by the key. */
    public static final class UnknownKey extends Exception {

        public UnknownKey(String reason) {
            super(reason);
        }

        public String reason() {
            return getMessage();
        }
    }

    /** The rule's gate refused the text, in its own words; nothing was written. */
    public static final class Refused extends Exception {

        public Refused(String reason) {
            super(reason);
        }

        public String reason() {
            return getMessage();
        }
    }

    /** The value as the rule now holds it. */
    public Object execute(String key, String text) throws UnknownKey, Refused {

        Optional<LiveKey> liveKey = catalogue.find(key);

        if (
                liveKey.isEmpty()
        ) {
            throw new UnknownKey(
                    "no live rule goes by '" + key + "'");
        }

        ConfigValue<?> held;
        try {
            held = liveKey.get().holding(text);
        } catch (IllegalArgumentException refused) {
            throw new Refused(
                    refused.getMessage());
        }

        settingsRepository.save(
                key,
                String.valueOf(held.value()));

        return held.value();
    }
}
