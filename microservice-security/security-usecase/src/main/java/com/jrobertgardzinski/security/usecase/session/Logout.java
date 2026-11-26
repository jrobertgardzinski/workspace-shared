package com.jrobertgardzinski.security.usecase.session;

import com.jrobertgardzinski.security.domain.repository.SessionRepository;
import com.jrobertgardzinski.security.domain.vo.StoredSession;
import com.jrobertgardzinski.security.domain.vo.token.RefreshToken;

import java.util.Optional;

/**
 * Ends a session: the refresh token names the session, and removing it invalidates the whole
 * session at once — its refresh token can no longer be refreshed and its access token (whose hash
 * lived on the same record) no longer authorizes. Idempotent: logging out an unknown or already
 * removed session is a no-op.
 */
public class Logout {

    private final SessionRepository sessionRepository;

    public Logout(SessionRepository sessionRepository) {
        this.sessionRepository = sessionRepository;
    }

    public void execute(RefreshToken refreshToken) {

        Optional<StoredSession> session = sessionRepository.findByRefreshToken(refreshToken);

        if (
                session.isEmpty()
        ) {
            return;
        }

        // end the whole lineage, not just this token, so no rotated remnant lingers
        sessionRepository.revokeFamily(
                session.get().family());
    }
}
