package com.jrobertgardzinski.security.application.account;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.security.domain.vo.PurgeChoices;
import com.jrobertgardzinski.security.orchestration.account.CompensateOverduePurges;
import com.jrobertgardzinski.security.orchestration.account.CompensatePurge;
import com.jrobertgardzinski.security.orchestration.account.CompletePurge;
import com.jrobertgardzinski.security.usecase.account.DeleteAccount;
import com.jrobertgardzinski.security.usecase.account.StartAccountDeletion;

import java.util.Map;
import java.util.UUID;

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
    private final DeleteAccount deleteAccount;
    private final OrchestrationRunner runner;
    private final CompletePurge completePurge;
    private final CompensatePurge compensatePurge;
    private final CompensateOverduePurges compensateOverduePurges;

    public AccountDeletionService(
                    StartAccountDeletion startAccountDeletion,
                    DeleteAccount deleteAccount,
                    OrchestrationRunner runner,
                    CompletePurge completePurge,
                    CompensatePurge compensatePurge,
                    CompensateOverduePurges compensateOverduePurges) {
        this.startAccountDeletion = startAccountDeletion;
        this.deleteAccount = deleteAccount;
        this.runner = runner;
        this.completePurge = completePurge;
        this.compensatePurge = compensatePurge;
        this.compensateOverduePurges = compensateOverduePurges;
    }

    /**
     * {@code accessToken} is the bearer token as sent, or null when there was none. {@code purge}
     * is an administrator's decision per content axis ({@code memes -> KEEP_POPULAR_ANONYMIZED:100}),
     * or null or empty for each service's default.
     */
    public StartAccountDeletion.Result start(
                    String callerEmail,
                    String accessToken,
                    String userEmail,
                    Map<String, String> purge) {

        return startAccountDeletion.execute(
                new Caller(
                        Email.of(callerEmail)),
                accessToken,
                () -> Email.of(userEmail),
                () -> PurgeChoices.of(purge));
    }

    /**
     * The content services announced their purge done, in the outcome message {@code outcomeId}: a
     * second delivery of it is a {@code Duplicate}. {@code sagaId} is the deletion the outcome names,
     * or null when it names none and the address alone has to find it.
     */
    public OrchestrationRunner.Delivery<CompletePurge.Result> completePurgeOnce(
                    String outcomeId,
                    UUID sagaId,
                    String email) {

        return runner.runOnce(
                outcomeId,
                completePurge,
                new CompletePurge.Input(
                        sagaId,
                        () -> Email.of(email)));
    }

    /** The same, for an outcome with no id to remember it by: no duplicate is caught. */
    public CompletePurge.Result completePurge(UUID sagaId, String email) {

        return runner.run(
                completePurge,
                new CompletePurge.Input(
                        sagaId,
                        () -> Email.of(email)));
    }

    /** The content services announced their purge FAILED, in the outcome message {@code outcomeId}. */
    public OrchestrationRunner.Delivery<CompensatePurge.Result> compensateOnce(
                    String outcomeId,
                    UUID sagaId,
                    String email) {

        return runner.runOnce(
                outcomeId,
                compensatePurge,
                new CompensatePurge.Input(
                        sagaId,
                        () -> Email.of(email)));
    }

    /** The same, for an outcome with no id to remember it by: no duplicate is caught. */
    public CompensatePurge.Result compensate(UUID sagaId, String email) {

        return runner.run(
                compensatePurge,
                new CompensatePurge.Input(
                        sagaId,
                        () -> Email.of(email)));
    }

    /** The clock's turn: answers with the accounts whose deletion nobody answered for in time. */
    public CompensateOverduePurges.Unlocked compensateOverdue() {

        return runner.run(
                compensateOverduePurges,
                null);
    }

    /**
     * An account whose address was never verified is deleted outright: it could never sign in, so
     * it has posted nothing and there is no content to wait for. The address comes from the
     * accounts themselves, so one the domain cannot build is a broken row, not a refusal.
     */
    public void deleteNeverVerified(String email) {

        deleteAccount.execute(
                Email.of(email));
    }
}
