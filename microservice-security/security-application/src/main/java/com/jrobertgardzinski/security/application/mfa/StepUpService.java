package com.jrobertgardzinski.security.application.mfa;

import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.password.domain.PlaintextPassword;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.security.domain.vo.StepUpAction;
import com.jrobertgardzinski.security.orchestration.mfa.ContinueStepUp;
import com.jrobertgardzinski.security.orchestration.mfa.StepUp;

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
     * one that does not construct (absent, blank) is the use case's to judge, and it answers like
     * a wrong one.
     */
    public StepUp.Result start(String callerEmail, String accessToken, String action, String password) {

        return runner.run(
                stepUp,
                new StepUp.Input(
                        callerOf(callerEmail),
                        () -> StepUpAction.of(action),
                        accessToken,
                        () -> PlaintextPassword.of(password)));
    }

    public ContinueStepUp.Result presentFactor(String callerEmail, String ticket, String proof) {

        return runner.run(
                continueStepUp,
                new ContinueStepUp.Input(
                        callerOf(callerEmail),
                        ticket,
                        proof));
    }

    private static Caller callerOf(String callerEmail) {
        return new Caller(
                Email.of(callerEmail));
    }
}
