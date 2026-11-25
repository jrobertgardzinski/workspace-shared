package com.jrobertgardzinski.security.domain.vo;

import com.jrobertgardzinski.config.ConfigValue;

/** How long a refresh token stays valid, in hours; the deployment's property over the code default. */
public record RefreshTokenValidityInHours(Integer value) implements ConfigValue<Integer> {

    /** The name this validity goes by on every level of a deployment's configuration ladder. */
    public static final String KEY = "security.session.refresh.token.validity.hours";

    /** A token valid for zero hours is one nobody can use, minted on every sign-in. */
    public static final int MIN = 1;

    /**
     * A year. This one is legitimately long — "stay signed in on my phone" is a refresh token
     * measured in weeks — and it is revocable, which is what makes that safe. A ceiling is still a
     * ceiling: past a year, a session nobody has touched is not a session anybody wants back.
     */
    public static final int MAX = 8760;

    public static final RefreshTokenValidityInHours DEFAULT = new RefreshTokenValidityInHours(24);

    public RefreshTokenValidityInHours {
        if (value < MIN) throw new IllegalArgumentException("TokenValidityInHours must be >= " + MIN);
        if (value > MAX) throw new IllegalArgumentException("TokenValidityInHours must be <= " + MAX);
    }

    @Override
    public String key() {
        return KEY;
    }

    @Override
    public Integer defaultValue() {
        return DEFAULT.value();
    }

    @Override
    public RefreshTokenValidityInHours holding(Integer value) {
        return new RefreshTokenValidityInHours(value);
    }
}
