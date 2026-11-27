package com.jrobertgardzinski.security.application.session;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.security.domain.vo.ActiveSession;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.security.domain.vo.SessionRefreshRequest;
import com.jrobertgardzinski.security.domain.vo.token.RefreshToken;
import com.jrobertgardzinski.security.orchestration.session.ListActiveSessions;
import com.jrobertgardzinski.security.orchestration.session.Logout;
import com.jrobertgardzinski.security.orchestration.session.RefreshSession;
import com.jrobertgardzinski.security.orchestration.session.RevokeAllSessions;

import java.util.List;

/**
 * The bridge for what happens to a session after sign-in: refreshing it, ending it, listing the
 * caller's sessions and ending all of them. Strings in; what comes back is what the use case
 * answered.
 */
public final class SessionService {

    private final OrchestrationRunner runner;
    private final RefreshSession refreshSession;
    private final Logout logout;
    private final ListActiveSessions listActiveSessions;
    private final RevokeAllSessions revokeAllSessions;

    public SessionService(
                    OrchestrationRunner runner,
                    RefreshSession refreshSession,
                    Logout logout,
                    ListActiveSessions listActiveSessions,
                    RevokeAllSessions revokeAllSessions) {
        this.runner = runner;
        this.refreshSession = refreshSession;
        this.logout = logout;
        this.listActiveSessions = listActiveSessions;
        this.revokeAllSessions = revokeAllSessions;
    }

    public RefreshSession.Result refresh(String refreshToken) {

        return runner.run(
                refreshSession,
                new RefreshSession.Input(
                        new SessionRefreshRequest(
                                new RefreshToken(refreshToken))));
    }

    public Logout.Result logout(String refreshToken) {

        return runner.run(
                logout,
                new Logout.Input(
                        new RefreshToken(refreshToken)));
    }

    public List<ActiveSession> list(String callerEmail) {

        return runner.run(
                listActiveSessions,
                new ListActiveSessions.Input(
                        callerOf(callerEmail)));
    }

    public RevokeAllSessions.Result revokeAll(String callerEmail) {

        return runner.run(
                revokeAllSessions,
                new RevokeAllSessions.Input(
                        callerOf(callerEmail)));
    }

    private static Caller callerOf(String callerEmail) {
        return new Caller(
                Email.of(callerEmail));
    }
}
