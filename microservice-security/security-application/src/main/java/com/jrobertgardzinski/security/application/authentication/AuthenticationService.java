package com.jrobertgardzinski.security.application.authentication;

import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.password.domain.PlaintextPassword;
import com.jrobertgardzinski.security.domain.vo.IpAddress;
import com.jrobertgardzinski.security.domain.vo.Source;
import com.jrobertgardzinski.security.orchestration.authentication.Authentication;
import com.jrobertgardzinski.security.orchestration.authentication.ContinueAuthentication;

/**
 * The bridge for signing in: the password step, and the factor steps a sign-in with enrolled
 * factors goes through afterwards. The framework side hands over plain strings; this builds the
 * domain's candidates from them and hands back what the use case decided.
 *
 * <p>Both steps share ONE per-source window, counted by the use cases. Per ticket the attempts are
 * capped, but tickets are not: somebody holding the password can open one after another (a correct
 * password clears the brute-force count rather than adding to it) and buy five guesses at the
 * second factor each time, and every ticket for a code factor mails the victim another code. So
 * the loop is bounded by the source, whichever half of it is being spun.
 */
public final class AuthenticationService {

    private final OrchestrationRunner runner;
    private final Authentication authentication;
    private final ContinueAuthentication continueAuthentication;

    public AuthenticationService(
                    OrchestrationRunner runner,
                    Authentication authentication,
                    ContinueAuthentication continueAuthentication) {
        this.runner = runner;
        this.authentication = authentication;
        this.continueAuthentication = continueAuthentication;
    }

    public Authentication.Result authenticate(String email, String password, String ipAddress, String userAgent) {

        return runner.run(
                authentication,
                new Authentication.Input(
                        () -> new Source(
                                IpAddress.of(ipAddress),
                                userAgent),
                        () -> Email.of(email),
                        () -> PlaintextPassword.of(password)));
    }

    public ContinueAuthentication.Result presentFactor(String ticket, String proof, String ipAddress) {

        return runner.run(
                continueAuthentication,
                new ContinueAuthentication.Input(
                        ticket,
                        proof,
                        () -> IpAddress.of(ipAddress)));
    }
}
