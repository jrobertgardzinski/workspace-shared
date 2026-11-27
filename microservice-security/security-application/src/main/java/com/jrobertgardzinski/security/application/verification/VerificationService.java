package com.jrobertgardzinski.security.application.verification;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.security.domain.vo.IpAddress;
import com.jrobertgardzinski.security.domain.vo.token.VerificationToken;
import com.jrobertgardzinski.security.orchestration.verification.RequestEmailVerification;
import com.jrobertgardzinski.security.orchestration.verification.VerifyEmail;

/**
 * The bridge for proving that an address is one's own: asking for the link, and presenting the
 * token it carried. Strings in; what comes back is what the use case decided.
 */
public final class VerificationService {

    private final OrchestrationRunner runner;
    private final RequestEmailVerification requestEmailVerification;
    private final VerifyEmail verifyEmail;

    public VerificationService(
                    OrchestrationRunner runner,
                    RequestEmailVerification requestEmailVerification,
                    VerifyEmail verifyEmail) {
        this.runner = runner;
        this.requestEmailVerification = requestEmailVerification;
        this.verifyEmail = verifyEmail;
    }

    public RequestEmailVerification.Result requestLink(String email, String ipAddress) {

        return runner.run(
                requestEmailVerification,
                new RequestEmailVerification.Input(
                        () -> Email.of(email),
                        () -> IpAddress.of(ipAddress)));
    }

    public VerifyEmail.Result verify(String token) {

        return runner.run(
                verifyEmail,
                new VerifyEmail.Input(
                        () -> new VerificationToken(token)));
    }
}
