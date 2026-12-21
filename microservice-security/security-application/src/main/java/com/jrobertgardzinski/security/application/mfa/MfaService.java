package com.jrobertgardzinski.security.application.mfa;

import com.jrobertgardzinski.security.domain.vo.token.AccessToken;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.security.domain.vo.FactorType;
import com.jrobertgardzinski.security.orchestration.mfa.ConfirmEnrolment;
import com.jrobertgardzinski.security.orchestration.mfa.CountUnusedRecoveryCodes;
import com.jrobertgardzinski.security.orchestration.mfa.EnrolFactor;
import com.jrobertgardzinski.security.orchestration.mfa.GenerateRecoveryCodes;
import com.jrobertgardzinski.security.orchestration.mfa.ListFactors;
import com.jrobertgardzinski.security.orchestration.mfa.RemoveFactor;

import java.util.Optional;

/**
 * The bridge for what a signed-in person does with their own second factors: seeing them,
 * enrolling one in two steps, removing one, and minting recovery codes. Strings in; what comes
 * back is what the use case decided. Everything here is against the caller's own account.
 *
 * <p>Whatever changes what it takes to sign in later sits behind a fresh step-up, and the gate is
 * in the use case: it spends the one-shot elevation and answers {@code StepUpRequired} when there
 * was none to spend. So each of those takes the bearer token as sent, when there was one.
 */
public final class MfaService {

    private final OrchestrationRunner runner;
    private final ListFactors listFactors;
    private final EnrolFactor enrolFactor;
    private final ConfirmEnrolment confirmEnrolment;
    private final RemoveFactor removeFactor;
    private final GenerateRecoveryCodes generateRecoveryCodes;
    private final CountUnusedRecoveryCodes countUnusedRecoveryCodes;

    public MfaService(
                    OrchestrationRunner runner,
                    ListFactors listFactors,
                    EnrolFactor enrolFactor,
                    ConfirmEnrolment confirmEnrolment,
                    RemoveFactor removeFactor,
                    GenerateRecoveryCodes generateRecoveryCodes,
                    CountUnusedRecoveryCodes countUnusedRecoveryCodes) {
        this.runner = runner;
        this.listFactors = listFactors;
        this.enrolFactor = enrolFactor;
        this.confirmEnrolment = confirmEnrolment;
        this.removeFactor = removeFactor;
        this.generateRecoveryCodes = generateRecoveryCodes;
        this.countUnusedRecoveryCodes = countUnusedRecoveryCodes;
    }

    public ListFactors.Result factors(String callerEmail) {

        return runner.run(
                listFactors,
                new ListFactors.Input(
                        () -> new Caller(Email.of(callerEmail))));
    }

    /** {@code target} is where a code factor should send its codes; none is the caller's own address. */
    public EnrolFactor.Result startEnrolment(
                    String callerEmail,
                    Optional<String> accessToken,
                    String type,
                    Optional<String> target) {

        return runner.run(
                enrolFactor,
                new EnrolFactor.Input(
                        () -> new Caller(Email.of(callerEmail)),
                        () -> accessToken.map(AccessToken::new).orElseThrow(IllegalArgumentException::new),
                        () -> FactorType.of(type),
                        target));
    }

    public ConfirmEnrolment.Result confirmEnrolment(String callerEmail, String type, Optional<String> proof) {

        return runner.run(
                confirmEnrolment,
                new ConfirmEnrolment.Input(
                        () -> new Caller(Email.of(callerEmail)),
                        () -> FactorType.of(type),
                        proof));
    }

    public RemoveFactor.Result removeFactor(String callerEmail, Optional<String> accessToken, String type) {

        return runner.run(
                removeFactor,
                new RemoveFactor.Input(
                        () -> new Caller(Email.of(callerEmail)),
                        () -> accessToken.map(AccessToken::new).orElseThrow(IllegalArgumentException::new),
                        () -> FactorType.of(type)));
    }

    public GenerateRecoveryCodes.Result generateRecoveryCodes(String callerEmail, Optional<String> accessToken) {

        return runner.run(
                generateRecoveryCodes,
                new GenerateRecoveryCodes.Input(
                        () -> new Caller(Email.of(callerEmail)),
                        () -> accessToken.map(AccessToken::new).orElseThrow(IllegalArgumentException::new)));
    }

    public CountUnusedRecoveryCodes.Result unusedRecoveryCodes(String callerEmail) {

        return runner.run(
                countUnusedRecoveryCodes,
                new CountUnusedRecoveryCodes.Input(
                        () -> new Caller(Email.of(callerEmail))));
    }

}
