package com.jrobertgardzinski.security.orchestration.session;

import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.security.domain.repository.SessionRepository;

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
            Caller caller) {
    }

    public sealed interface Result {

        record Revoked() implements Result {}
    }

    @Override
    protected Result execute(Input input) {

        sessionRepository.revokeAllSessions(input.caller().email());

        return new Result.Revoked();
    }
}
