package com.jrobertgardzinski.security.application.passwordreset;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.email.domain.InvalidEmailException;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.password.domain.PlaintextPassword;
import com.jrobertgardzinski.security.domain.vo.IpAddress;
import com.jrobertgardzinski.security.domain.vo.token.PasswordResetToken;
import com.jrobertgardzinski.security.orchestration.passwordreset.RequestPasswordReset;
import com.jrobertgardzinski.security.orchestration.passwordreset.ResetPassword;

import java.util.Optional;

/**
 * The bridge for a forgotten password: asking for the link, and setting a new password with the
 * token it carried. Strings in; what comes back is what the use case decided.
 *
 * <p>The password is a candidate, not an object: one that does not construct is a broken rule the
 * judge reports. So is everything else that may not construct; each use case names its own.
 *
 * <p>A scenario is not called, it is handed to the runner: the runner opens the transaction its
 * kind promises ({@link RequestPasswordReset} is all or nothing), and tells the metrics how it went.
 */
public final class PasswordResetService {

    private final OrchestrationRunner runner;
    private final RequestPasswordReset requestPasswordReset;
    private final ResetPassword resetPassword;

    public PasswordResetService(
                    OrchestrationRunner runner,
                    RequestPasswordReset requestPasswordReset,
                    ResetPassword resetPassword) {
        this.runner = runner;
        this.requestPasswordReset = requestPasswordReset;
        this.resetPassword = resetPassword;
    }

    // state of the ART
    public RequestPasswordReset.Result requestLink(Optional<String> email, String ipAddress) {

        return runner.run(
                requestPasswordReset,
                new RequestPasswordReset.Input(
                        () -> email.map(Email::of).orElseThrow(InvalidEmailException::missing),
                        () -> IpAddress.of(ipAddress)));
    }

    public ResetPassword.Result reset(Optional<String> token, Optional<String> newPassword) {

        return runner.run(
                resetPassword,
                new ResetPassword.Input(
                        () -> token.map(PasswordResetToken::new).orElseThrow(IllegalArgumentException::new),
                        () -> newPassword.map(PlaintextPassword::of).orElseThrow(IllegalArgumentException::new)));
    }
}
