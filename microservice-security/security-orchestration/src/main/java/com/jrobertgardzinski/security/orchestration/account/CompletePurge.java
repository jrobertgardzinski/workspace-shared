package com.jrobertgardzinski.security.orchestration.account;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.email.domain.InvalidEmailException;
import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.security.domain.repository.UserRepository;
import com.jrobertgardzinski.security.usecase.account.AccountDeletionSagaRepository;
import com.jrobertgardzinski.security.usecase.account.AnswerContentSide;
import com.jrobertgardzinski.security.usecase.account.ClosureAnnouncer;
import com.jrobertgardzinski.security.usecase.account.DeleteAccount;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * The content side hid everything the user had: the user is deleted for good and a goodbye goes out.
 * The step of the deletion saga an outcome message starts, once per message (the runner's inbox).
 *
 * <p>Duplicates and strays change nothing: the store's STARTED→COMPLETED latch admits exactly one
 * caller. {@code sagaId} is the saga the outcome is ABOUT, echoed back by the content side; a null
 * one (an outcome from before the correlation existed, or hand-published) settles whichever deletion
 * is running for the address, as every outcome once did.
 *
 * <p>The content side then hears what became of the account, whatever this step did: destroyed content
 * follows a deleted account, and a surviving account gets its content back.
 *
 * <p>All or nothing: the latch, the deletion, the goodbye and the answer (outbox rows) commit together.
 * When they do not, {@link CompensatePurge} keeps the account and answers that it stays.
 */
public final class CompletePurge
        extends AllOrNothing<CompletePurge.Input, CompletePurge.Result> {

    private final AccountDeletionSagaRepository accountDeletionSagaRepository;
    private final DeleteAccount deleteAccount;
    private final ClosureAnnouncer closureAnnouncer;
    private final AnswerContentSide answerContentSide;
    private final Clock clock;

    public CompletePurge(
                    AccountDeletionSagaRepository accountDeletionSagaRepository,
                    UserRepository userRepository,
                    DeleteAccount deleteAccount,
                    ClosureAnnouncer closureAnnouncer,
                    Clock clock) {
        this.accountDeletionSagaRepository = accountDeletionSagaRepository;
        this.deleteAccount = deleteAccount;
        this.closureAnnouncer = closureAnnouncer;
        this.answerContentSide = new AnswerContentSide(userRepository, closureAnnouncer);
        this.clock = clock;
    }

    /**
     * @param sagaId     the deletion the outcome names; when it names none, the address alone has to find it
     * @param portalCase whom to answer: the content side's handle on its case. None when it asks nothing,
     *                   because it had its content destroyed before it said so (outcomes from before the
     *                   answer existed)
     */
    public record Input(
            Optional<UUID> sagaId,
            Optional<UUID> portalCase,
            Supplier<Email> emailCandidate) {

        /** An outcome that asks for no answer. */
        public Input(Optional<UUID> sagaId, Supplier<Email> emailCandidate) {
            this(sagaId, Optional.empty(), emailCandidate);
        }
    }

    public sealed interface Result {

        /** The account is deleted for good and the goodbye is out. */
        record Completed() implements Result {}

        /**
         * The content side destroyed the content and said so AFTER this service had given up on the deletion,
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

        final Email email;
        try {
            email = input.emailCandidate().get();
        } catch (InvalidEmailException unreadable) {
            return new Result.UnreadableEmail();
        }

        if (
                !accountDeletionSagaRepository.complete(input.sagaId(), email.value(), Instant.now(clock))
        ) {
            if (input.portalCase().isPresent()) {
                // nothing was destroyed yet, so a deletion given up on in the meantime needs no
                // human: the content side hears that the account stays, and gives the content back
                answerContentSide.execute(input.portalCase().get(), email);
                return new Result.NoRunningDeletion();
            }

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
        input.portalCase().ifPresent(portalCase -> answerContentSide.execute(portalCase, email));

        return new Result.Completed();
    }
}
