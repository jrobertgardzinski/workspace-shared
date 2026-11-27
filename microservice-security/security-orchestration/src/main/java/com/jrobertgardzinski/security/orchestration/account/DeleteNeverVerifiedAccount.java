package com.jrobertgardzinski.security.orchestration.account;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.security.usecase.account.DeleteAccount;

import java.util.function.Supplier;

/**
 * Deletes an account whose address was never verified, outright: it could never sign in, so it
 * has posted nothing and there is no content to wait for.
 *
 * <p>The clock's sweep finds such accounts and runs this once per account, so a sweep that fails
 * halfway has still finished the accounts it reached. The address comes from the accounts
 * themselves, so one the domain cannot build is a broken row, not a refusal: it throws, and the
 * account stays for the next sweep.
 */
public final class DeleteNeverVerifiedAccount
        extends AllOrNothing<DeleteNeverVerifiedAccount.Input, DeleteNeverVerifiedAccount.Result> {

    private final DeleteAccount deleteAccount;

    public DeleteNeverVerifiedAccount(DeleteAccount deleteAccount) {
        this.deleteAccount = deleteAccount;
    }

    public record Input(
            Supplier<Email> emailCandidate) {
    }

    public sealed interface Result {

        record Deleted() implements Result {}
    }

    @Override
    protected Result execute(Input input) {

        deleteAccount.execute(
                input.emailCandidate().get());

        return new Result.Deleted();
    }
}
