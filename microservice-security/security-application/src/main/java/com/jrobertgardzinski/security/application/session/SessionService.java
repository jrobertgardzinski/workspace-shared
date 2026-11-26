package com.jrobertgardzinski.security.application.session;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.security.domain.vo.ActiveSession;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.security.domain.vo.SessionRefreshRequest;
import com.jrobertgardzinski.security.domain.vo.token.RefreshToken;
import com.jrobertgardzinski.security.usecase.session.ListActiveSessions;
import com.jrobertgardzinski.security.usecase.session.Logout;
import com.jrobertgardzinski.security.usecase.session.RefreshSession;
import com.jrobertgardzinski.security.usecase.session.RevokeAllSessions;

import java.util.List;

/**
 * The bridge for what happens to a session after sign-in: refreshing it, ending it, listing the
 * caller's sessions and ending all of them. Strings in; what comes back is what the use case
 * answered.
 */
public final class SessionService {

    private final RefreshSession refreshSession;
    private final Logout logout;
    private final ListActiveSessions listActiveSessions;
    private final RevokeAllSessions revokeAllSessions;

    public SessionService(
                    RefreshSession refreshSession,
                    Logout logout,
                    ListActiveSessions listActiveSessions,
                    RevokeAllSessions revokeAllSessions) {
        this.refreshSession = refreshSession;
        this.logout = logout;
        this.listActiveSessions = listActiveSessions;
        this.revokeAllSessions = revokeAllSessions;
    }

    public RefreshSession.Result refresh(String refreshToken) {

        return refreshSession.execute(
                new SessionRefreshRequest(
                        new RefreshToken(refreshToken)));
    }

    public void logout(String refreshToken) {

        logout.execute(
                new RefreshToken(refreshToken));
    }

    public List<ActiveSession> list(String callerEmail) {

        return listActiveSessions.execute(
                callerOf(callerEmail));
    }

    public void revokeAll(String callerEmail) {

        revokeAllSessions.execute(
                callerOf(callerEmail));
    }

    private static Caller callerOf(String callerEmail) {
        return new Caller(
                Email.of(callerEmail));
    }
}
