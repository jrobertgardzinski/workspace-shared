package com.jrobertgardzinski.security.application.account;

import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.password.domain.PlaintextPassword;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.security.domain.vo.IpAddress;
import com.jrobertgardzinski.security.domain.vo.token.VerificationToken;
import com.jrobertgardzinski.security.orchestration.account.ChangePassword;
import com.jrobertgardzinski.security.orchestration.account.ConfirmEmailChange;
import com.jrobertgardzinski.security.orchestration.account.RequestEmailChange;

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
                    String currentPassword,
                    String newPassword,
                    String ipAddress) {

        return runner.run(
                changePassword,
                new ChangePassword.Input(
                        callerOf(callerEmail),
                        () -> PlaintextPassword.of(currentPassword),
                        () -> PlaintextPassword.of(newPassword),
                        () -> IpAddress.of(ipAddress)));
    }

    /** {@code accessToken} is the bearer token as sent, or null when there was none. */
    public RequestEmailChange.Result requestEmailChange(String callerEmail, String accessToken, String newEmail) {

        return runner.run(
                requestEmailChange,
                new RequestEmailChange.Input(
                        callerOf(callerEmail),
                        accessToken,
                        () -> Email.of(newEmail)));
    }

    public ConfirmEmailChange.Result confirmEmailChange(String token) {

        return runner.run(
                confirmEmailChange,
                new ConfirmEmailChange.Input(
                        () -> new VerificationToken(token)));
    }

    private static Caller callerOf(String callerEmail) {
        return new Caller(
                Email.of(callerEmail));
    }
}
