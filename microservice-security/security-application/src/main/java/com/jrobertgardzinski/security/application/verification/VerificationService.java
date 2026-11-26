package com.jrobertgardzinski.security.application.verification;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.security.domain.vo.IpAddress;
import com.jrobertgardzinski.security.domain.vo.token.VerificationToken;
import com.jrobertgardzinski.security.usecase.verification.RequestEmailVerification;
import com.jrobertgardzinski.security.usecase.verification.VerifyEmail;

/**
 * The bridge for proving that an address is one's own: asking for the link, and presenting the
 * token it carried. Strings in; what comes back is what the use case decided.
 */
public final class VerificationService {

    private final RequestEmailVerification requestEmailVerification;
    private final VerifyEmail verifyEmail;

    public VerificationService(
                    RequestEmailVerification requestEmailVerification,
                    VerifyEmail verifyEmail) {
        this.requestEmailVerification = requestEmailVerification;
        this.verifyEmail = verifyEmail;
    }

    public RequestEmailVerification.Result requestLink(String email, String ipAddress) {

        return requestEmailVerification.execute(
                () -> Email.of(email),
                () -> IpAddress.of(ipAddress));
    }

    public VerifyEmail.Result verify(String token) {

        return verifyEmail.execute(
                () -> new VerificationToken(token));
    }
}
