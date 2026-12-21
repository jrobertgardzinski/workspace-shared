package com.jrobertgardzinski.security.orchestration.account;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.email.domain.InvalidEmailException;
import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.security.usecase.account.AccountDeletionSagaRepository;
import com.jrobertgardzinski.security.usecase.account.ClosureAnnouncer;
import com.jrobertgardzinski.security.usecase.account.DeleteAccount;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * The content side announced its purge done: the user is deleted for good and a goodbye goes out.
 * The step of the deletion saga an outcome message starts, once per message (the runner's inbox).
 *
 * <p>Duplicates and strays change nothing: the store's STARTED→COMPLETED latch admits exactly one
 * caller. {@code sagaId} is the saga the outcome is ABOUT, echoed back by the content side; a null
 * one (an outcome from before the correlation existed, or hand-published) settles whichever deletion
 * is running for the address, as every outcome once did.
 *
 * <p>All or nothing: the latch, the deletion and the goodbye (an outbox row) commit together.
 */
public final class CompletePurge
        extends AllOrNothing<CompletePurge.Input, CompletePurge.Result> {

    private final AccountDeletionSagaRepository accountDeletionSagaRepository;
    private final DeleteAccount deleteAccount;
    private final ClosureAnnouncer closureAnnouncer;
    private final Clock clock;

    public CompletePurge(
                    AccountDeletionSagaRepository accountDeletionSagaRepository,
                    DeleteAccount deleteAccount,
                    ClosureAnnouncer closureAnnouncer,
                    Clock clock) {
        this.accountDeletionSagaRepository = accountDeletionSagaRepository;
        this.deleteAccount = deleteAccount;
        this.closureAnnouncer = closureAnnouncer;
        this.clock = clock;
    }

    /** @param sagaId the deletion the outcome names; when it names none, the address alone has to find it */
    public record Input(
            Optional<UUID> sagaId,
            Supplier<Email> emailCandidate) {
    }

    public sealed interface Result {

        /** The account is deleted for good and the goodbye is out. */
        record Completed() implements Result {}

        /**
         * The content side confirmed its purge AFTER this service had given up on the deletion,
         * unlocked the account and apologised. The account exists; its content does not. Not a
         * duplicate, and not routine: this one needs a human.
         */
        record ContentErasedAfterCompensation() implements Result {}

        /** A duplicate of an outcome already applied, or a stray: nothing was running to settle. */
        record NoRunningDeletion() implements Result {}

        /** The outcome names an address nobody can read, so it is about no deletion of ours. */
        record UnreadableEmail() implements Result {}
    }

    @Override
    protected Result execute(Input input) {

        Email email;
        try {
            email = input.emailCandidate().get();
        } catch (InvalidEmailException unreadable) {
            return new Result.UnreadableEmail();
        }

        if (
                !accountDeletionSagaRepository.complete(input.sagaId(), email.value(), Instant.now(clock))
        ) {
            // two very different reasons to be here. A duplicate of an outcome already applied is
            // routine. A genuine confirmation arriving after this service COMPENSATED is not: the
            // content was erased anyway, after the account was unlocked and the apology sent
            if (
                    accountDeletionSagaRepository.lastSagaWasCompensated(email.value())
            ) {
                return new Result.ContentErasedAfterCompensation();
            }

            return new Result.NoRunningDeletion();
        }

        deleteAccount.execute(email);
        closureAnnouncer.goodbye(email);

        return new Result.Completed();
    }
}
