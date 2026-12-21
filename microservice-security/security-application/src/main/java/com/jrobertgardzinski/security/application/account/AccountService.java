package com.jrobertgardzinski.security.application.account;

import com.jrobertgardzinski.security.domain.vo.token.AccessToken;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.email.domain.InvalidEmailException;
import com.jrobertgardzinski.password.domain.PlaintextPassword;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.security.domain.vo.IpAddress;
import com.jrobertgardzinski.security.domain.vo.token.VerificationToken;
import com.jrobertgardzinski.security.orchestration.account.ChangePassword;
import com.jrobertgardzinski.security.orchestration.account.ConfirmEmailChange;
import com.jrobertgardzinski.security.orchestration.account.RequestEmailChange;

import java.util.Optional;

/**
 * The bridge for what a signed-in person changes about their own account: the password and the
 * address. Strings in; what comes back is what the use case decided.
 */
public final class AccountService {

    private final OrchestrationRunner runner;
    private final ChangePassword changePassword;
    private final RequestEmailChange requestEmailChange;
    private final ConfirmEmailChange confirmEmailChange;

    public AccountService(
                    OrchestrationRunner runner,
                    ChangePassword changePassword,
                    RequestEmailChange requestEmailChange,
                    ConfirmEmailChange confirmEmailChange) {
        this.runner = runner;
        this.changePassword = changePassword;
        this.requestEmailChange = requestEmailChange;
        this.confirmEmailChange = confirmEmailChange;
    }

    public ChangePassword.Result changePassword(
                    String callerEmail,
                    Optional<String> currentPassword,
                    Optional<String> newPassword,
                    String ipAddress) {

        return runner.run(
                changePassword,
                new ChangePassword.Input(
                        () -> new Caller(Email.of(callerEmail)),
                        () -> currentPassword.map(PlaintextPassword::of).orElseThrow(IllegalArgumentException::new),
                        () -> newPassword.map(PlaintextPassword::of).orElseThrow(IllegalArgumentException::new),
                        () -> IpAddress.of(ipAddress)));
    }

    /** {@code accessToken} is the bearer token as sent, when there was one. */
    public RequestEmailChange.Result requestEmailChange(
                    String callerEmail,
                    Optional<String> accessToken,
                    Optional<String> newEmail) {

        return runner.run(
                requestEmailChange,
                new RequestEmailChange.Input(
                        () -> new Caller(Email.of(callerEmail)),
                        () -> accessToken.map(AccessToken::new).orElseThrow(IllegalArgumentException::new),
                        () -> newEmail.map(Email::of).orElseThrow(InvalidEmailException::missing)));
    }

    public ConfirmEmailChange.Result confirmEmailChange(Optional<String> token) {

        return runner.run(
                confirmEmailChange,
                new ConfirmEmailChange.Input(
                        () -> token.map(VerificationToken::new).orElseThrow(IllegalArgumentException::new)));
    }

}
