package com.jrobertgardzinski.security.application.mfa;

import com.jrobertgardzinski.security.domain.vo.token.AccessToken;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.password.domain.PlaintextPassword;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.security.domain.vo.StepUpAction;
import com.jrobertgardzinski.security.orchestration.mfa.ContinueStepUp;
import com.jrobertgardzinski.security.orchestration.mfa.StepUp;

import java.util.Optional;

/**
 * The bridge for step-up authentication: re-proving yourself for a sensitive action. Starting it
 * decides, per action, whether a password and/or factors are needed; the factor step walks the
 * chain. Passing elevates the caller's access token for a short window, which the sensitive
 * action then spends. Strings in; what comes back is what the use case decided.
 *
 * <p>Both steps are authenticated, so the caller is known, and the use cases count their window
 * per CALLER. A request with no authenticated caller never gets this far; the edge answers it
 * before anything is counted.
 */
public final class StepUpService {

    private final OrchestrationRunner runner;
    private final StepUp stepUp;
    private final ContinueStepUp continueStepUp;

    public StepUpService(
                    OrchestrationRunner runner,
                    StepUp stepUp,
                    ContinueStepUp continueStepUp) {
        this.runner = runner;
        this.stepUp = stepUp;
        this.continueStepUp = continueStepUp;
    }

    /**
     * {@code accessToken} is the bearer token as sent. The password is handed over as a candidate:
     * one that was not given or does not construct is the use case's to judge, and it answers like
     * a wrong one.
     */
    public StepUp.Result start(
                    String callerEmail,
                    Optional<String> accessToken,
                    Optional<String> action,
                    Optional<String> password) {

        return runner.run(
                stepUp,
                new StepUp.Input(
                        () -> new Caller(Email.of(callerEmail)),
                        () -> action.map(StepUpAction::of).orElseThrow(IllegalArgumentException::new),
                        () -> accessToken.map(AccessToken::new).orElseThrow(IllegalArgumentException::new),
                        () -> password.map(PlaintextPassword::of).orElseThrow(IllegalArgumentException::new)));
    }

    public ContinueStepUp.Result presentFactor(String callerEmail, Optional<String> ticket, Optional<String> proof) {

        return runner.run(
                continueStepUp,
                new ContinueStepUp.Input(
                        () -> new Caller(Email.of(callerEmail)),
                        ticket,
                        proof));
    }

}
