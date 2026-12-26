package com.jrobertgardzinski.security.orchestration.account;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.email.domain.InvalidEmailException;
import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.security.domain.repository.UserRepository;
import com.jrobertgardzinski.security.usecase.account.AccountDeletionSagaRepository;
import com.jrobertgardzinski.security.usecase.account.AnswerContentSide;
import com.jrobertgardzinski.security.usecase.account.ClosureAnnouncer;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * The account is not deleted after all: it unlocks and the user is apologised to. Either the content
 * side announced that hiding FAILED, or it hid everything and the deletion itself failed here; then
 * it waits to hear that the account stays.
 * The step of the deletion saga an outcome message starts, once per message (the runner's inbox).
 *
 * <p>All or nothing: the latch, the unlocked account and the apology (an outbox row) commit
 * together.
 */
public final class CompensatePurge
        extends AllOrNothing<CompensatePurge.Input, CompensatePurge.Result> {

    private final AccountDeletionSagaRepository accountDeletionSagaRepository;
    private final UserRepository userRepository;
    private final ClosureAnnouncer closureAnnouncer;
    private final AnswerContentSide answerContentSide;
    private final Clock clock;

    public CompensatePurge(
                    AccountDeletionSagaRepository accountDeletionSagaRepository,
                    UserRepository userRepository,
                    ClosureAnnouncer closureAnnouncer,
                    Clock clock) {
        this.accountDeletionSagaRepository = accountDeletionSagaRepository;
        this.userRepository = userRepository;
        this.closureAnnouncer = closureAnnouncer;
        this.answerContentSide = new AnswerContentSide(userRepository, closureAnnouncer);
        this.clock = clock;
    }

    /**
     * @param sagaId     the deletion the outcome names; when it names none, the address alone has to find it
     * @param portalCase whom to answer; none when the content side gave up itself and wants no answer
     */
    public record Input(
            Optional<UUID> sagaId,
            Optional<UUID> portalCase,
            Supplier<Email> emailCandidate) {

        /** The content side gave up: it asks for no answer. */
        public Input(Optional<UUID> sagaId, Supplier<Email> emailCandidate) {
            this(sagaId, Optional.empty(), emailCandidate);
        }
    }

    public sealed interface Result {

        /** The account is unlocked again and the apology is out. */
        record Compensated() implements Result {}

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

        boolean compensated =
                accountDeletionSagaRepository.compensate(input.sagaId(), email.value(), Instant.now(clock));
        if (compensated) {
            userRepository.clearPendingDeletion(email);
            closureAnnouncer.apology(email);
        }
        input.portalCase().ifPresent(portalCase -> answerContentSide.execute(portalCase, email));

        return compensated ? new Result.Compensated() : new Result.NoRunningDeletion();
    }
}
