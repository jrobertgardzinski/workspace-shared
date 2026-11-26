package com.jrobertgardzinski.security.usecase.account;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.email.domain.InvalidEmailException;
import com.jrobertgardzinski.security.config.account.AccountDeletionConfig;
import com.jrobertgardzinski.security.domain.entity.User;
import com.jrobertgardzinski.security.domain.repository.UserRepository;
import com.jrobertgardzinski.security.domain.vo.AccountClosure;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Identity's side of closing an account whose content lives in other services: the DISTRIBUTED
 * answer to {@link ContentPurge}. The orchestration of the purge itself lives with the content
 * ({@code microservice-offboarding} in the portal); this is only where each deletion stands here,
 * and what follows from every step.
 *
 * <p>Everything below exists because there is no shared transaction: the fact has to be announced
 * durably, the answer arrives minutes later, and a safety net has to assume the other side died.
 * {@link #begin} opens the saga for an account {@link StartAccountDeletion} has just locked and
 * announces the FACT that deletion was requested; the fact ferries the leaver's purge choices
 * without knowing their vocabulary. The content side answers with ONE outcome:
 * {@link #completePurge} (the user is deleted for good, a goodbye goes out) or {@link #compensate}
 * (the account unlocks, an apology goes out). {@link #compensateOverdue} is the safety net for a
 * dead orchestrator: no outcome at all in time unlocks the account too. All transitions are
 * idempotent, because at-least-once delivery makes duplicates a fact of life.
 *
 * <p>An identity-only deployment (no portal, for example security and the F1 game) does not wait
 * ({@link AccountDeletionConfig#awaitPortalPurge()} is false): there is no content to purge
 * anywhere, so the account is deleted at once.
 *
 * <p>Nothing here writes a log line or knows a topic. Every step answers with what happened, named,
 * and whoever called decides what an operator should read about it.
 */
public class AccountDeletionSaga {

    private final AccountDeletionSagaStore accountDeletionSagaStore;
    private final ClosureAnnouncer closureAnnouncer;
    private final DeleteAccount deleteAccount;
    private final UserRepository userRepository;
    private final AccountDeletionConfig config;
    private final Clock clock;

    public AccountDeletionSaga(
                    AccountDeletionSagaStore accountDeletionSagaStore,
                    ClosureAnnouncer closureAnnouncer,
                    DeleteAccount deleteAccount,
                    UserRepository userRepository,
                    AccountDeletionConfig config,
                    Clock clock) {
        this.accountDeletionSagaStore = accountDeletionSagaStore;
        this.closureAnnouncer = closureAnnouncer;
        this.deleteAccount = deleteAccount;
        this.userRepository = userRepository;
        this.config = config;
        this.clock = clock;
    }

    public sealed interface Begun {

        /** The saga is open and the fact is out: the content services have it from here. */
        record Announced() implements Begun {}

        /**
         * A deletion for this address is already running: the account is locked, the fact is out
         * and the content side is working on it. This request joins the one under way.
         */
        record AlreadyUnderWay() implements Begun {}

        /** This deployment has no content services to wait for: the account is gone already. */
        record DeletedAtOnce() implements Begun {}
    }

    public sealed interface Completion {

        /** The account is deleted for good and the goodbye is out. */
        record Completed() implements Completion {}

        /**
         * The content side confirmed its purge AFTER this service had given up on the deletion,
         * unlocked the account and apologised. The account exists; its content does not. Not a
         * duplicate, and not routine: this one needs a human.
         */
        record ContentErasedAfterCompensation() implements Completion {}

        /** A duplicate of an outcome already applied, or a stray: nothing was running to settle. */
        record NoRunningDeletion() implements Completion {}

        /** The outcome names an address nobody can read, so it is about no deletion of ours. */
        record UnreadableEmail() implements Completion {}
    }

    public sealed interface Compensation {

        /** The account is unlocked again and the apology is out. */
        record Compensated() implements Compensation {}

        /** A duplicate of an outcome already applied, or a stray: nothing was running to settle. */
        record NoRunningDeletion() implements Compensation {}

        /** The outcome names an address nobody can read, so it is about no deletion of ours. */
        record UnreadableEmail() implements Compensation {}
    }

    public Begun begin(AccountClosure closure) {

        Email email = closure.target();

        if (
                !config.awaitPortalPurge()
        ) {
            // identity-only deployment: no portal, no content, nothing to wait for
            deleteAccount.execute(email);
            closureAnnouncer.goodbye(email);

            return new Begun.DeletedAtOnce();
        }

        UUID sagaId = UUID.randomUUID();

        // announcing a deletion that is already running would fork a second saga whose outcome
        // settles the first one's row, so the store admits one per address and says which call
        // opened it
        if (
                !accountDeletionSagaStore.start(sagaId, email.value(), Instant.now(clock))
        ) {
            return new Begun.AlreadyUnderWay();
        }

        // the leaver by identity, beside the address: what the content side keys its rows on.
        // Absent only for an account this service cannot find
        Optional<User> leaver = userRepository.findBy(email);
        closureAnnouncer.announce(
                closure,
                sagaId,
                leaver.map(User::id));

        return new Begun.Announced();
    }

    /**
     * The content side announced its purge done: the user is deleted for good and a goodbye goes
     * out. Duplicates and strays change nothing: the store's STARTED→COMPLETED latch admits exactly
     * one caller.
     *
     * <p>{@code sagaId} is the saga the outcome is ABOUT, echoed back by the content side; a null
     * one (an outcome from before the correlation existed, or hand-published) settles whichever
     * deletion is running for the address, as every outcome once did.
     */
    public Completion completePurge(UUID sagaId, Supplier<Email> emailCandidate) {

        Email email;
        try {
            email = emailCandidate.get();
        } catch (InvalidEmailException unreadable) {
            return new Completion.UnreadableEmail();
        }

        if (
                !accountDeletionSagaStore.complete(sagaId, email.value(), Instant.now(clock))
        ) {
            // two very different reasons to be here. A duplicate of an outcome already applied is
            // routine. A genuine confirmation arriving after this service COMPENSATED is not: the
            // content was erased anyway, after the account was unlocked and the apology sent
            if (
                    accountDeletionSagaStore.lastSagaWasCompensated(email.value())
            ) {
                return new Completion.ContentErasedAfterCompensation();
            }

            return new Completion.NoRunningDeletion();
        }

        deleteAccount.execute(email);
        closureAnnouncer.goodbye(email);

        return new Completion.Completed();
    }

    /** The content side announced the purge FAILED: the account unlocks and the user is apologised to. */
    public Compensation compensate(UUID sagaId, Supplier<Email> emailCandidate) {

        Email email;
        try {
            email = emailCandidate.get();
        } catch (InvalidEmailException unreadable) {
            return new Compensation.UnreadableEmail();
        }

        if (
                !accountDeletionSagaStore.compensate(sagaId, email.value(), Instant.now(clock))
        ) {
            return new Compensation.NoRunningDeletion();
        }

        userRepository.clearPendingDeletion(email);
        closureAnnouncer.apology(email);

        return new Compensation.Compensated();
    }

    /**
     * The safety net: no outcome AT ALL in time (a dead orchestrator) unlocks the account too.
     * Answers with the accounts it unlocked.
     */
    public List<Email> compensateOverdue() {

        Instant now = Instant.now(clock);
        List<Email> unlocked = new ArrayList<>();

        for (String overdue : accountDeletionSagaStore.compensateOverdue(now.minus(config.purgeTimeout()), now)) {
            Email email = Email.of(overdue);
            userRepository.clearPendingDeletion(email);
            closureAnnouncer.apology(email);
            unlocked.add(email);
        }

        return unlocked;
    }
}
