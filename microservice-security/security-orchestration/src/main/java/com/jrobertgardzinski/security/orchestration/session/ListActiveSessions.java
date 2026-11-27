package com.jrobertgardzinski.security.orchestration.session;

import com.jrobertgardzinski.orchestration.ReadOnly;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.security.domain.repository.SessionRepository;
import com.jrobertgardzinski.security.domain.vo.ActiveSession;

import java.util.function.Supplier;
import java.util.List;

/**
 * Lists a user's currently active sessions, so they can see where they are signed in and choose to
 * revoke them.
 */
public final class ListActiveSessions
        extends ReadOnly<ListActiveSessions.Input, ListActiveSessions.Result> {

    private final SessionRepository sessionRepository;

    public ListActiveSessions(SessionRepository sessionRepository) {
        this.sessionRepository = sessionRepository;
    }

    public record Input(
            Supplier<Caller> callerCandidate) {
    }

    public sealed interface Result {

        record Sessions(List<ActiveSession> sessions) implements Result {}

        /** The caller could not be read: there is nobody to act for. */
        record UnreadableCaller() implements Result {}
    }

    @Override
    protected Result execute(Input input) {

        Caller caller;
        try {
            caller = input.callerCandidate().get();
        } catch (IllegalArgumentException unreadable) {
            return new Result.UnreadableCaller();
        }

        return new Result.Sessions(
                sessionRepository.listActiveSessions(caller.email()));
    }
}
