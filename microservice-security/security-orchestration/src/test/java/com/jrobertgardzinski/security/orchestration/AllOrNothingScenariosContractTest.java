package com.jrobertgardzinski.security.orchestration;

import com.jrobertgardzinski.email.config.EmailPolicy;
import com.jrobertgardzinski.email.policy.AdmitEmail;
import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.orchestration.test.contract.AllOrNothingContract;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.security.domain.vo.IpAddress;
import com.jrobertgardzinski.security.orchestration.account.ChangePassword;
import com.jrobertgardzinski.security.orchestration.account.ConfirmEmailChange;
import com.jrobertgardzinski.security.orchestration.account.DeleteNeverVerifiedAccount;
import com.jrobertgardzinski.security.orchestration.passwordreset.ResetPassword;
import com.jrobertgardzinski.security.orchestration.registration.Register;
import com.jrobertgardzinski.security.usecase.account.DeleteAccount;
import com.jrobertgardzinski.security.usecase.password.VerifyPassword;
import com.jrobertgardzinski.security.usecase.verification.StartEmailVerification;
import io.qameta.allure.Epic;
import io.qameta.allure.Feature;
import org.junit.jupiter.api.Nested;

import static com.jrobertgardzinski.security.orchestration.SecurityWorld.ALICE;
import static com.jrobertgardzinski.security.orchestration.SecurityWorld.BOB;
import static com.jrobertgardzinski.security.orchestration.SecurityWorld.CHANGE_LINK;
import static com.jrobertgardzinski.security.orchestration.SecurityWorld.CLOCK;
import static com.jrobertgardzinski.security.orchestration.SecurityWorld.HASHING;
import static com.jrobertgardzinski.security.orchestration.SecurityWorld.LINK_TTL;
import static com.jrobertgardzinski.security.orchestration.SecurityWorld.NEW_PASSWORD;
import static com.jrobertgardzinski.security.orchestration.SecurityWorld.PASSWORD;
import static com.jrobertgardzinski.security.orchestration.SecurityWorld.RESET_LINK;

/**
 * The scenarios that write to several repositories, where a half-done write would hurt: broken just
 * before the commit they leave everything as it was; run cleanly they commit once. Scenarios with a
 * single write are left out, and the password reset request and the account deletion saga have
 * contract tests of their own.
 */
@Epic("Orchestration")
@Feature("All or nothing")
class AllOrNothingScenariosContractTest {

    private abstract static class OnSecurityWorld<I, O> extends AllOrNothingContract<I, O> {

        final SecurityWorld world = new SecurityWorld();

        @Override
        protected FakeTransactions transactions() {
            return world.database;
        }

        @Override
        protected Object state() {
            return world.state();
        }
    }

    /** The new password, the spent link and the end of the old sessions: a thief's session must not survive. */
    @Nested
    class ResetPasswordContractTest extends OnSecurityWorld<ResetPassword.Input, ResetPassword.Result> {

        @Override
        protected AllOrNothing<ResetPassword.Input, ResetPassword.Result> orchestration() {
            return new ResetPassword(world.mailedLinks, world.users, world.createPasswordHash,
                    world.sessions, LINK_TTL, CLOCK);
        }

        @Override
        protected ResetPassword.Input input() {
            return new ResetPassword.Input(() -> RESET_LINK, () -> NEW_PASSWORD);
        }
    }

    /** The new password and the end of the old one's sessions. */
    @Nested
    class ChangePasswordContractTest extends OnSecurityWorld<ChangePassword.Input, ChangePassword.Result> {

        @Override
        protected AllOrNothing<ChangePassword.Input, ChangePassword.Result> orchestration() {
            return new ChangePassword(world.users, new VerifyPassword(world.users, HASHING),
                    world.createPasswordHash, world.sessions, world.throttle);
        }

        @Override
        protected ChangePassword.Input input() {
            return new ChangePassword.Input(() -> new Caller(ALICE), () -> PASSWORD, () -> NEW_PASSWORD,
                    () -> IpAddress.of("192.168.0.1"));
        }
    }

    /** The account moves together with its factors: moved apart, it would sign in without the second one. */
    @Nested
    class ConfirmEmailChangeContractTest extends OnSecurityWorld<ConfirmEmailChange.Input, ConfirmEmailChange.Result> {

        @Override
        protected AllOrNothing<ConfirmEmailChange.Input, ConfirmEmailChange.Result> orchestration() {
            return new ConfirmEmailChange(world.mailedLinks, world.users, world.factors, world.sessions,
                    LINK_TTL, CLOCK);
        }

        @Override
        protected ConfirmEmailChange.Input input() {
            return new ConfirmEmailChange.Input(() -> CHANGE_LINK);
        }
    }

    /** The account and the mail that makes it usable: without the link nobody could ever sign in to it. */
    @Nested
    class RegisterContractTest extends OnSecurityWorld<Register.Input, Register.Result> {

        @Override
        protected AllOrNothing<Register.Input, Register.Result> orchestration() {
            return new Register(world.users, new AdmitEmail(new EmailPolicy()),
                    world.createPasswordHash,
                    new StartEmailVerification(world.users, (email, token) -> world.mail.append(email)),
                    world.mail::append, world.throttle);
        }

        @Override
        protected Register.Input input() {
            return new Register.Input(() -> BOB, () -> PASSWORD, () -> IpAddress.of("192.168.0.1"));
        }
    }

    /** The account and everything held under its address. */
    @Nested
    class DeleteNeverVerifiedAccountContractTest
            extends OnSecurityWorld<DeleteNeverVerifiedAccount.Input, DeleteNeverVerifiedAccount.Result> {

        @Override
        protected AllOrNothing<DeleteNeverVerifiedAccount.Input, DeleteNeverVerifiedAccount.Result> orchestration() {
            return new DeleteNeverVerifiedAccount(
                    new DeleteAccount(world.users, world.sessions, world.factors, world.mailedLinks));
        }

        @Override
        protected DeleteNeverVerifiedAccount.Input input() {
            return new DeleteNeverVerifiedAccount.Input(() -> ALICE);
        }
    }
}
