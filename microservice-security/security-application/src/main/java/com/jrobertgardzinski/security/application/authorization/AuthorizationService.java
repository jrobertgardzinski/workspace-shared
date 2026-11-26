package com.jrobertgardzinski.security.application.authorization;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.security.domain.vo.token.AccessToken;
import com.jrobertgardzinski.security.usecase.authorization.Authorize;
import com.jrobertgardzinski.security.usecase.mfa.MfaCompliance;

/**
 * The bridge for the question in front of every protected resource: whose request is this, and
 * may that person go everywhere yet. Strings in; what comes back is what was decided.
 */
public final class AuthorizationService {

    private final Authorize authorize;
    private final MfaCompliance mfaCompliance;

    public AuthorizationService(
                    Authorize authorize,
                    MfaCompliance mfaCompliance) {
        this.authorize = authorize;
        this.mfaCompliance = mfaCompliance;
    }

    /** {@code accessToken} is the bearer token as sent, or null when there was none. */
    public Authorize.Result authorize(String accessToken) {

        return authorize.execute(
                () -> new AccessToken(accessToken));
    }

    /**
     * Whether the account carries as many factors as its roles demand. An account under its floor
     * has a real session, boxed to becoming compliant: which doors stay open to it is the edge's
     * to say, because doors are paths.
     */
    public boolean meetsMfaFloor(String email) {

        return mfaCompliance.isCompliant(
                Email.of(email));
    }
}
