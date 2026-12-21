package com.jrobertgardzinski.security.application.registration;

import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.email.domain.InvalidEmailException;
import com.jrobertgardzinski.password.domain.PlaintextPassword;
import com.jrobertgardzinski.security.domain.vo.IpAddress;
import com.jrobertgardzinski.security.orchestration.registration.Register;

import java.util.Optional;

/**
 * The bridge for opening an account. The framework side hands over plain strings; this turns them
 * into the domain's candidates and hands back what the use case decided.
 *
 * <p>An address is refused on one of three levels, and the caller hears all three the same way:
 * <ol>
 *   <li>it was not given: an empty {@link Optional};</li>
 *   <li>it has no address's shape: {@link Email#of};</li>
 *   <li>this deployment will not have it (blocked, disposable, not the company's):
 *       {@code AdmitEmail}, inside the scenario.</li>
 * </ol>
 * The first two are decided here but not thrown here: what travels is a candidate, and a candidate
 * that does not construct is a broken rule the judges report. A password goes the same way.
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

    public Register.Result register(Optional<String> email, Optional<String> password, String ipAddress) {

        return runner.run(
                register,
                new Register.Input(
                        () -> email.map(Email::of).orElseThrow(InvalidEmailException::missing),
                        () -> password.map(PlaintextPassword::of).orElseThrow(IllegalArgumentException::new),
                        () -> IpAddress.of(ipAddress)));
    }
}
