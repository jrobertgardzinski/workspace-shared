package com.jrobertgardzinski.security.domain;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.security.domain.vo.token.AccessToken;
import com.jrobertgardzinski.security.domain.vo.token.expiration.AccessTokenExpiration;

/**
 * Outbound port that mints the access-token VALUE for a new session. The domain does not care what
 * the value looks like — it stores and compares it as an opaque secret either way (which is what
 * keeps logout and revoke-all instant). An adapter may mint a random string, or a signed JWT whose
 * claims other services can verify offline without calling back.
 */
@FunctionalInterface
public interface AccessTokenMintPort {

    AccessToken mint(Email email, AccessTokenExpiration expiration);

    /** Opaque random values — the minimal mint, right for unit tests and fallbacks. */
    AccessTokenMintPort RANDOM = (email, expiration) -> AccessToken.random();
}
