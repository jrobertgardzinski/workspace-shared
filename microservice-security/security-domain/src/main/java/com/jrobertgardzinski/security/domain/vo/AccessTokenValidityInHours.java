package com.jrobertgardzinski.security.domain.vo;

import com.jrobertgardzinski.config.ConfigValue;

/** How long an access token stays valid, in hours; the deployment's property over the code default. */
public record AccessTokenValidityInHours(Integer value) implements ConfigValue<Integer> {

    /** The name this validity goes by on every level of a deployment's configuration ladder. */
    public static final String KEY = "security.session.access.token.validity.hours";

    /** A token valid for zero hours is one nobody can use, minted on every sign-in. */
    public static final int MIN = 1;

    /**
     * A day. An access token is the one this service cannot take back before it expires — offline
     * verifiers hold it against the JWK set and never ask again — so its whole design rests on
     * being short-lived and refreshed. Past a day it is not a session token any more, it is a
     * password with an expiry date.
     */
    public static final int MAX = 24;

    public static final AccessTokenValidityInHours DEFAULT = new AccessTokenValidityInHours(1);

    public AccessTokenValidityInHours {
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
    public AccessTokenValidityInHours holding(Integer value) {
        return new AccessTokenValidityInHours(value);
    }
}
