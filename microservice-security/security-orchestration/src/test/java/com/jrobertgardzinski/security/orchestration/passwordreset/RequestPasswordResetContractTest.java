package com.jrobertgardzinski.security.orchestration.passwordreset;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.orchestration.test.contract.AllOrNothingContract;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.orchestration.test.messaging.InMemoryOutbox;
import com.jrobertgardzinski.password.domain.HashedPassword;
import com.jrobertgardzinski.security.domain.entity.User;
import com.jrobertgardzinski.security.domain.repository.FakeMailedLinkRepository;
import com.jrobertgardzinski.security.domain.repository.FakeUserRepository;
import com.jrobertgardzinski.security.domain.vo.IpAddress;
import com.jrobertgardzinski.security.usecase.throttle.SourceThrottle;
import io.qameta.allure.Epic;
import io.qameta.allure.Feature;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

/**
 * A reset link is remembered and mailed together, or not at all: the transaction promise of
 * {@link RequestPasswordReset}, proven in the layer that makes it. No framework, no container and
 * no application layer above: the scenario, its ports, and one database that breaks on request.
 *
 * <p>The two tables and the outbox the mail leaves through belong to ONE {@link FakeTransactions},
 * as in production they are tables of one PostgreSQL. The contract breaks the transaction just
 * before its commit and looks at what is left. {@code ResetRequestAtomicityTest} in
 * security-infrastructure asks the same question of the real database, through HTTP.
 *
 * <p>The throttle's window is not part of the state: it is memory in production too, so a request
 * that rolled back has still spent one of its source's window.
 */
@Epic("Orchestration")
@Feature("Request password reset")
class RequestPasswordResetContractTest
        extends AllOrNothingContract<RequestPasswordReset.Input, RequestPasswordReset.Result> {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-07-30T12:00:00Z"), ZoneOffset.UTC);
    private static final Email OWNER = Email.of("owner@example.com");

    private final FakeTransactions database = new FakeTransactions();
    private final FakeUserRepository userRepository = new FakeUserRepository(database, CLOCK);
    private final FakeMailedLinkRepository mailedLinkRepository = new FakeMailedLinkRepository(database, CLOCK);
    /** Who was mailed: only ever what committed. */
    private final List<Email> mailed = new ArrayList<>();
    private final InMemoryOutbox<Email> outbox = new InMemoryOutbox<>(database, mailed::add);

    {
        userRepository.save(new User(OWNER, new HashedPassword("hash:old")));
    }

    @Override
    protected FakeTransactions transactions() {
        return database;
    }

    @Override
    protected AllOrNothing<RequestPasswordReset.Input, RequestPasswordReset.Result> orchestration() {
        return new RequestPasswordReset(
                mailedLinkRepository,
                userRepository,
                (email, token) -> outbox.append(email),
                new SourceThrottle(5, Duration.ofMinutes(15), CLOCK));
    }

    @Override
    protected RequestPasswordReset.Input input() {
        return new RequestPasswordReset.Input(
                () -> OWNER,
                () -> IpAddress.of("192.168.0.1"));
    }

    @Override
    protected Object state() {
        return List.of(
                mailedLinkRepository.hasPendingResetFor(OWNER),
                List.copyOf(mailed));
    }
}
