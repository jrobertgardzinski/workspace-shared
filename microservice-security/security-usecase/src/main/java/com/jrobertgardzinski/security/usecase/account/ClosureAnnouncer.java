package com.jrobertgardzinski.security.usecase.account;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.security.domain.vo.AccountClosure;

import java.util.Optional;
import java.util.UUID;

/**
 * What the account-deletion saga says to the world outside this service: the fact that a deletion
 * was requested, to the content services; whether the account went, once they have hidden everything; and one of two
 * mails to the person it concerns.
 *
 * <p>All of it must be DURABLE and must commit with the saga's own state: an announcement lost
 * after the account locked leaves it locked with nobody working on it, and one sent for a lock
 * that rolled back has the content purged for an account that still exists. How that is achieved
 * (an outbox, in production) is the adapter's business, and so are the topics and the wire shape.
 */
public interface ClosureAnnouncer {

    /**
     * The deletion was requested and the account is locked. {@code sagaId} is the handle the
     * content side echoes back on its outcome; {@code leaver} is the account's identity, absent
     * only for an address this service holds no account under.
     */
    void announce(AccountClosure closure, UUID sagaId, Optional<UserId> leaver);

    /**
     * The content side hid everything and asked; the account is gone, so it may destroy what it hid.
     * {@code portalCase} is the content side's own handle, echoed.
     */
    void accountGone(UUID portalCase, Email account);

    /** The same question, the other answer: the account stays, so the content comes back. */
    void accountStays(UUID portalCase, Email account);

    /** The account is gone for good. */
    void goodbye(Email to);

    /** The deletion did not go through, and the account is unlocked again. */
    void apology(Email to);
}
