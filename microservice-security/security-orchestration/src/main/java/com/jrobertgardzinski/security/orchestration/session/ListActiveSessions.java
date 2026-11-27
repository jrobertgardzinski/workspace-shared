package com.jrobertgardzinski.security.orchestration.session;

import com.jrobertgardzinski.orchestration.ReadOnly;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.security.domain.repository.SessionRepository;
import com.jrobertgardzinski.security.domain.vo.ActiveSession;

import java.util.List;

/**
 * Lists a user's currently active sessions, so they can see where they are signed in and choose to
 * revoke them.
 */
public final class ListActiveSessions
        extends ReadOnly<ListActiveSessions.Input, List<ActiveSession>> {

    private final SessionRepository sessionRepository;

    public ListActiveSessions(SessionRepository sessionRepository) {
        this.sessionRepository = sessionRepository;
    }

    public record Input(
            Caller caller) {
    }

    @Override
    protected List<ActiveSession> execute(Input input) {
        return sessionRepository.listActiveSessions(input.caller().email());
    }
}
