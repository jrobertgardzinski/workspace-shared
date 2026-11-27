package com.jrobertgardzinski.security.application.registration;

import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.password.domain.PlaintextPassword;
import com.jrobertgardzinski.security.domain.vo.IpAddress;
import com.jrobertgardzinski.security.orchestration.registration.Register;

/**
 * The bridge for opening an account. The framework side hands over plain strings; this turns them
 * into the domain's candidates and hands back what the use case decided.
 *
 * <p>The strings become candidates, not objects: an address or a password that does not construct
 * is a broken rule the judges report, not an exception thrown here.
 */
public final class RegistrationService {

    private final OrchestrationRunner runner;
    private final Register register;

    public RegistrationService(
                    OrchestrationRunner runner,
                    Register register) {
        this.runner = runner;
        this.register = register;
    }

    public Register.Result register(String email, String password, String ipAddress) {

        return runner.run(
                register,
                new Register.Input(
                        () -> Email.of(email),
                        () -> PlaintextPassword.of(password),
                        () -> IpAddress.of(ipAddress)));
    }
}
