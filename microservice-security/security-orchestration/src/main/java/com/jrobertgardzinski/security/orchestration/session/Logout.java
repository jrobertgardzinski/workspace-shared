package com.jrobertgardzinski.security.orchestration.session;

import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.security.domain.repository.SessionRepository;
import com.jrobertgardzinski.security.domain.vo.StoredSession;
import com.jrobertgardzinski.security.domain.vo.token.RefreshToken;

import java.util.Optional;
import java.util.function.Supplier;

/**
 * Ends a session: the refresh token names the session, and removing it invalidates the whole
 * session at once — its refresh token can no longer be refreshed and its access token (whose hash
 * lived on the same record) no longer authorizes. Idempotent: logging out an unknown or already
 * removed session is a no-op.
 */
public final class Logout
        extends AllOrNothing<Logout.Input, Logout.Result> {

    private final SessionRepository sessionRepository;

    public Logout(SessionRepository sessionRepository) {
        this.sessionRepository = sessionRepository;
    }

    public record Input(
            Supplier<RefreshToken> refreshTokenCandidate) {
    }

    public sealed interface Result {

        record SessionEnded() implements Result {}

        /** Unknown, or ended before: nothing to do, and the caller is told the same. */
        record NoSuchSession() implements Result {}

        /** Nothing was presented that could name a session. */
        record UnreadableToken() implements Result {}
    }

    @Override
    protected Result execute(Input input) {

        RefreshToken refreshToken;
        try {
            refreshToken = input.refreshTokenCandidate().get();
        } catch (IllegalArgumentException unreadable) {
            return new Result.UnreadableToken();
        }

        Optional<StoredSession> session = sessionRepository.findByRefreshToken(refreshToken);

        if (
                session.isEmpty()
        ) {
            return new Result.NoSuchSession();
        }

        // end the whole lineage, not just this token, so no rotated remnant lingers
        sessionRepository.revokeFamily(
                session.get().family());

        return new Result.SessionEnded();
    }
}
