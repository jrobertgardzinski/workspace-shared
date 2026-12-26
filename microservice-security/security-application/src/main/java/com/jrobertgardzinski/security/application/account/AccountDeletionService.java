package com.jrobertgardzinski.security.application.account;

import com.jrobertgardzinski.security.domain.vo.token.AccessToken;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.email.domain.InvalidEmailException;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.security.domain.vo.PurgeChoices;
import com.jrobertgardzinski.security.orchestration.account.CompensateOverduePurges;
import com.jrobertgardzinski.security.orchestration.account.CompensatePurge;
import com.jrobertgardzinski.security.orchestration.account.CompletePurge;
import com.jrobertgardzinski.security.orchestration.account.DeleteNeverVerifiedAccount;
import com.jrobertgardzinski.security.orchestration.account.StartAccountDeletion;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * The bridge for closing an account, from the request that starts it to the steps that finish it.
 * Strings in; what comes back is what the use case decided.
 *
 * <p>Closing is a saga: {@link StartAccountDeletion} locks the account at once (sessions revoked,
 * sign-in refused) and asks the content services to purge; their confirmation, not the request,
 * deletes the account for good. So the saga's other steps come in here too, from a topic and from
 * a clock rather than from a request, and each is a scenario handed to the runner:
 * {@link CompletePurge}, {@link CompensatePurge} (once per outcome message, when the message has an
 * id to remember it by) and {@link CompensateOverduePurges}.
 */
public final class AccountDeletionService {

    private final StartAccountDeletion startAccountDeletion;
    private final DeleteNeverVerifiedAccount deleteNeverVerifiedAccount;
    private final OrchestrationRunner runner;
    private final CompletePurge completePurge;
    private final CompensatePurge compensatePurge;
    private final CompensateOverduePurges compensateOverduePurges;

    public AccountDeletionService(
                    StartAccountDeletion startAccountDeletion,
                    DeleteNeverVerifiedAccount deleteNeverVerifiedAccount,
                    OrchestrationRunner runner,
                    CompletePurge completePurge,
                    CompensatePurge compensatePurge,
                    CompensateOverduePurges compensateOverduePurges) {
        this.startAccountDeletion = startAccountDeletion;
        this.deleteNeverVerifiedAccount = deleteNeverVerifiedAccount;
        this.runner = runner;
        this.completePurge = completePurge;
        this.compensatePurge = compensatePurge;
        this.compensateOverduePurges = compensateOverduePurges;
    }

    /**
     * {@code accessToken} is the bearer token as sent, when there was one. {@code purge} is an
     * administrator's decision per content axis ({@code memes -> KEEP_POPULAR_ANONYMIZED:100}); none,
     * or an empty one, is each service's default.
     */
    // what kind of shit this is? I WANT SUPPLIER PARAMS EVERYWHERE!
    public StartAccountDeletion.Result start(
                    String callerEmail,
                    Optional<String> accessToken,
                    String userEmail,
                    Optional<Map<String, String>> purge) {

        return runner.run(
                startAccountDeletion,
                new StartAccountDeletion.Input(
                        () -> new Caller(Email.of(callerEmail)),
                        () -> accessToken.map(AccessToken::new).orElseThrow(IllegalArgumentException::new),
                        () -> Email.of(userEmail),
                        () -> purge.map(PurgeChoices::of).orElseGet(PurgeChoices::serviceDefaults)));
    }

    /**
     * The content services hid everything and wait, in {@code portalCase}, to hear what becomes of
     * the account: it is deleted, or kept when it cannot be. A failure is not tried again first:
     * until somebody answers, the account is locked and its content hidden. {@code sagaId} is the
     * deletion the outcome message {@code outcomeId} names.
     */
    public OrchestrationRunner.Attempt<CompletePurge.Result> deleteOrKeep(
                    String outcomeId,
                    UUID portalCase,
                    Optional<UUID> sagaId,
                    Optional<String> email) {

        Supplier<Email> emailCandidate = () -> email.map(Email::of).orElseThrow(InvalidEmailException::missing);
        return runner.runOnceOrElse(
                outcomeId,
                completePurge, new CompletePurge.Input(sagaId, Optional.of(portalCase), emailCandidate),
                compensatePurge, new CompensatePurge.Input(sagaId, Optional.of(portalCase), emailCandidate));
    }

    /**
     * The content services announced their purge done, content destroyed and no answer awaited, in the
     * outcome message {@code outcomeId}: a second delivery of it is a {@code Duplicate}. {@code sagaId} is the deletion the outcome names;
     * when it names none, the address alone has to find it.
     */
    public OrchestrationRunner.Delivery<CompletePurge.Result> completePurgeOnce(
                    String outcomeId,
                    Optional<UUID> sagaId,
                    Optional<String> email) {

        return runner.runOnce(
                outcomeId,
                completePurge,
                new CompletePurge.Input(
                        sagaId,
                        () -> email.map(Email::of).orElseThrow(InvalidEmailException::missing)));
    }

    /** The same, for an outcome with no id to remember it by: no duplicate is caught. */
    public CompletePurge.Result completePurge(Optional<UUID> sagaId, Optional<String> email) {

        return runner.run(
                completePurge,
                new CompletePurge.Input(
                        sagaId,
                        () -> email.map(Email::of).orElseThrow(InvalidEmailException::missing)));
    }

    /** The content services announced their purge FAILED, in the outcome message {@code outcomeId}. */
    public OrchestrationRunner.Delivery<CompensatePurge.Result> compensateOnce(
                    String outcomeId,
                    Optional<UUID> sagaId,
                    Optional<String> email) {

        return runner.runOnce(
                outcomeId,
                compensatePurge,
                new CompensatePurge.Input(
                        sagaId,
                        () -> email.map(Email::of).orElseThrow(InvalidEmailException::missing)));
    }

    /** The same, for an outcome with no id to remember it by: no duplicate is caught. */
    public CompensatePurge.Result compensate(Optional<UUID> sagaId, Optional<String> email) {

        return runner.run(
                compensatePurge,
                new CompensatePurge.Input(
                        sagaId,
                        () -> email.map(Email::of).orElseThrow(InvalidEmailException::missing)));
    }

    /** The clock's turn: answers with the accounts whose deletion nobody answered for in time. */
    public CompensateOverduePurges.Unlocked compensateOverdue() {

        return runner.run(
                compensateOverduePurges,
                null);
    }

    /** The clock's sweep found an account whose address was never verified: it goes outright. */
    public DeleteNeverVerifiedAccount.Result deleteNeverVerified(String email) {

        return runner.run(
                deleteNeverVerifiedAccount,
                new DeleteNeverVerifiedAccount.Input(
                        () -> Email.of(email)));
    }
}
