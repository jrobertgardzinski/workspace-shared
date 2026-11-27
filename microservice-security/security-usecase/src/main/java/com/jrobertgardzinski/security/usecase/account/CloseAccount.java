package com.jrobertgardzinski.security.usecase.account;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.security.domain.repository.SessionRepository;
import com.jrobertgardzinski.security.domain.repository.UserRepository;
import com.jrobertgardzinski.security.domain.vo.AccountClosure;

/**
 * A closure already decided: the account locks at once — every session revoked, sign-in refused —
 * and only then is the content asked to go ({@link ContentPurge}). A purge that started while the
 * account was still usable would be a window in which the owner signs in to content that is being
 * deleted underneath them. Who may close which account, and what they must prove, is asked before
 * this, by the scenario that decides it.
 */
public class CloseAccount {

    private final UserRepository userRepository;
    private final SessionRepository sessionRepository;
    private final ContentPurge contentPurge;

    public CloseAccount(
                    UserRepository userRepository,
                    SessionRepository sessionRepository,
                    ContentPurge contentPurge) {
        this.userRepository = userRepository;
        this.sessionRepository = sessionRepository;
        this.contentPurge = contentPurge;
    }

    public void execute(AccountClosure closure) {

        Email email = closure.target();

        sessionRepository.revokeAllSessions(email);
        userRepository.markPendingDeletion(email);
        contentPurge.begin(closure);
    }
}
