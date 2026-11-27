package com.jrobertgardzinski.security.orchestration.session;

import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.security.domain.repository.SessionRepository;

import java.util.function.Supplier;

/**
 * Logs a user out everywhere: revokes every session the user holds, across all lineages, so no
 * refresh token can be refreshed and no access token authorizes any longer. Idempotent: a user
 * with no sessions is a no-op.
 */
public final class RevokeAllSessions
        extends AllOrNothing<RevokeAllSessions.Input, RevokeAllSessions.Result> {

    private final SessionRepository sessionRepository;

    public RevokeAllSessions(SessionRepository sessionRepository) {
        this.sessionRepository = sessionRepository;
    }

    public record Input(
            Supplier<Caller> callerCandidate) {
    }

    public sealed interface Result {

        record Revoked() implements Result {}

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

        sessionRepository.revokeAllSessions(caller.email());

        return new Result.Revoked();
    }
}
