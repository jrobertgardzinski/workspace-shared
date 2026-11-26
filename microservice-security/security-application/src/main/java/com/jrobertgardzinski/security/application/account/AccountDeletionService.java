package com.jrobertgardzinski.security.application.account;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.security.domain.vo.PurgeChoices;
import com.jrobertgardzinski.security.usecase.account.AccountDeletionSaga;
import com.jrobertgardzinski.security.usecase.account.DeleteAccount;
import com.jrobertgardzinski.security.usecase.account.StartAccountDeletion;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The bridge for closing an account, from the request that starts it to the steps that finish it.
 * Strings in; what comes back is what the use case decided.
 *
 * <p>Closing is a saga: {@link StartAccountDeletion} locks the account at once (sessions revoked,
 * sign-in refused) and asks the content services to purge; their confirmation, not the request,
 * deletes the account for good. So the saga's other steps come in here too, from a topic and from
 * a clock rather than from a request: {@link #completePurge}, {@link #compensate},
 * {@link #compensateOverdue}.
 */
public final class AccountDeletionService {

    private final StartAccountDeletion startAccountDeletion;
    private final AccountDeletionSaga accountDeletionSaga;
    private final DeleteAccount deleteAccount;

    public AccountDeletionService(
                    StartAccountDeletion startAccountDeletion,
                    AccountDeletionSaga accountDeletionSaga,
                    DeleteAccount deleteAccount) {
        this.startAccountDeletion = startAccountDeletion;
        this.accountDeletionSaga = accountDeletionSaga;
        this.deleteAccount = deleteAccount;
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
     * The content services announced their purge done. {@code sagaId} is the deletion the outcome
     * names, or null when it names none and the address alone has to find it.
     */
    public AccountDeletionSaga.Completion completePurge(UUID sagaId, String email) {

        return accountDeletionSaga.completePurge(
                sagaId,
                () -> Email.of(email));
    }

    /** The content services announced their purge FAILED. */
    public AccountDeletionSaga.Compensation compensate(UUID sagaId, String email) {

        return accountDeletionSaga.compensate(
                sagaId,
                () -> Email.of(email));
    }

    /** The clock's turn: answers with the addresses whose deletion nobody answered for in time. */
    public List<String> compensateOverdue() {

        return accountDeletionSaga.compensateOverdue().stream()
                .map(Email::value)
                .toList();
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
