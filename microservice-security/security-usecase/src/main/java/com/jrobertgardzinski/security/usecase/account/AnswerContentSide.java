package com.jrobertgardzinski.security.usecase.account;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.security.domain.repository.UserRepository;

import java.util.UUID;

/**
 * Tells the content side, which has hidden everything and waits, how the account stands now: gone,
 * so the content is destroyed, or still here, so it comes back. The answer is read off the account
 * itself, so it is true whatever led to it.
 */
public class AnswerContentSide {

    private final UserRepository users;
    private final ClosureAnnouncer announcer;

    public AnswerContentSide(UserRepository users, ClosureAnnouncer announcer) {
        this.users = users;
        this.announcer = announcer;
    }

    /** @param portalCase the content side's handle on its case, echoed */
    public void execute(UUID portalCase, Email account) {
        if (users.findBy(account).isPresent()) {
            announcer.accountStays(portalCase, account);
        } else {
            announcer.accountGone(portalCase, account);
        }
    }
}
