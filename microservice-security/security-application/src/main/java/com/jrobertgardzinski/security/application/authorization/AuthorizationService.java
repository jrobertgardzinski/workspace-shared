package com.jrobertgardzinski.security.application.authorization;

import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.security.domain.vo.token.AccessToken;
import com.jrobertgardzinski.security.orchestration.authorization.Authorize;
import com.jrobertgardzinski.security.orchestration.authorization.CheckMfaFloor;

import java.util.Optional;

/**
 * The bridge for the question in front of every protected resource: whose request is this, and
 * may that person go everywhere yet. Strings in; what comes back is what was decided.
 */
public final class AuthorizationService {

    private final OrchestrationRunner runner;
    private final Authorize authorize;
    private final CheckMfaFloor checkMfaFloor;

    public AuthorizationService(
                    OrchestrationRunner runner,
                    Authorize authorize,
                    CheckMfaFloor checkMfaFloor) {
        this.runner = runner;
        this.authorize = authorize;
        this.checkMfaFloor = checkMfaFloor;
    }

    /** {@code accessToken} is the bearer token as sent, when there was one. */
    public Authorize.Result authorize(Optional<String> accessToken) {

        return runner.run(
                authorize,
                new Authorize.Input(
                        () -> accessToken.map(AccessToken::new).orElseThrow(IllegalArgumentException::new)));
    }

    /** Whether the account carries as many factors as its roles demand. */
    public CheckMfaFloor.Result mfaFloor(String email) {

        return runner.run(
                checkMfaFloor,
                new CheckMfaFloor.Input(
                        () -> new Caller(Email.of(email))));
    }
}
