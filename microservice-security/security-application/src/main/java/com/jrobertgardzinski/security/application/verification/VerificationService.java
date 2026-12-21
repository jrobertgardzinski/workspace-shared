package com.jrobertgardzinski.security.application.verification;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.email.domain.InvalidEmailException;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.security.domain.vo.IpAddress;
import com.jrobertgardzinski.security.domain.vo.token.VerificationToken;
import com.jrobertgardzinski.security.orchestration.verification.RequestEmailVerification;
import com.jrobertgardzinski.security.orchestration.verification.VerifyEmail;

import java.util.Optional;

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

    public RequestEmailVerification.Result requestLink(Optional<String> email, String ipAddress) {

        return runner.run(
                requestEmailVerification,
                new RequestEmailVerification.Input(
                        () -> email.map(Email::of).orElseThrow(InvalidEmailException::missing),
                        () -> IpAddress.of(ipAddress)));
    }

    public VerifyEmail.Result verify(Optional<String> token) {

        return runner.run(
                verifyEmail,
                new VerifyEmail.Input(
                        () -> token.map(VerificationToken::new).orElseThrow(IllegalArgumentException::new)));
    }
}
