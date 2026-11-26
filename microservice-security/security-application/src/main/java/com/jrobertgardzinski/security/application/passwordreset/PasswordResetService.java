package com.jrobertgardzinski.security.application.passwordreset;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.password.domain.PlaintextPassword;
import com.jrobertgardzinski.security.domain.vo.IpAddress;
import com.jrobertgardzinski.security.domain.vo.token.PasswordResetToken;
import com.jrobertgardzinski.security.usecase.passwordreset.RequestPasswordReset;
import com.jrobertgardzinski.security.usecase.passwordreset.ResetPassword;

/**
 * The bridge for a forgotten password: asking for the link, and setting a new password with the
 * token it carried. Strings in; what comes back is what the use case decided.
 *
 * <p>The password is a candidate, not an object: one that does not construct is a broken rule the
 * judge reports. So is everything else that may not construct; each use case names its own.
 */
public final class PasswordResetService {

    private final RequestPasswordReset requestPasswordReset;
    private final ResetPassword resetPassword;

    public PasswordResetService(
                    RequestPasswordReset requestPasswordReset,
                    ResetPassword resetPassword) {
        this.requestPasswordReset = requestPasswordReset;
        this.resetPassword = resetPassword;
    }

    public RequestPasswordReset.Result requestLink(String email, String ipAddress) {

        return requestPasswordReset.execute(
                () -> Email.of(email),
                () -> IpAddress.of(ipAddress));
    }

    public ResetPassword.Result reset(String token, String newPassword) {

        return resetPassword.execute(
                () -> new PasswordResetToken(token),
                () -> PlaintextPassword.of(newPassword));
    }
}
