package com.jrobertgardzinski.security.orchestration;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.orchestration.test.messaging.InMemoryOutbox;
import com.jrobertgardzinski.password.domain.HashAlgorithmPort;
import com.jrobertgardzinski.password.domain.HashedPassword;
import com.jrobertgardzinski.password.domain.PlaintextPassword;
import com.jrobertgardzinski.password.policy.CreatePasswordHash;
import com.jrobertgardzinski.password.policy.PasswordPolicy;
import com.jrobertgardzinski.security.domain.AccessTokenMintPort;
import com.jrobertgardzinski.security.domain.entity.EnrolledFactor;
import com.jrobertgardzinski.security.domain.entity.SessionTokens;
import com.jrobertgardzinski.security.domain.entity.User;
import com.jrobertgardzinski.security.domain.repository.FakeEnrolledFactorRepository;
import com.jrobertgardzinski.security.domain.repository.FakeMailedLinkRepository;
import com.jrobertgardzinski.security.domain.repository.FakeSessionRepository;
import com.jrobertgardzinski.security.domain.repository.FakeUserRepository;
import com.jrobertgardzinski.security.domain.vo.AccessTokenValidityInHours;
import com.jrobertgardzinski.security.domain.vo.EmailChange;
import com.jrobertgardzinski.security.domain.vo.FactorType;
import com.jrobertgardzinski.security.domain.vo.RefreshTokenValidityInHours;
import com.jrobertgardzinski.security.domain.vo.SessionTokensConfig;
import com.jrobertgardzinski.security.domain.vo.token.PasswordResetToken;
import com.jrobertgardzinski.security.domain.vo.token.VerificationToken;
import com.jrobertgardzinski.security.usecase.throttle.SourceThrottle;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * This service's database, in memory: every repository keeps its rows in ONE engine, so a rollback
 * takes all of them back together. {@link #ALICE} has a password, a session, a second factor, a
 * reset link and a requested move to {@link #NEW_ADDRESS} before any test begins.
 */
final class SecurityWorld {

    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-07-30T12:00:00Z"), ZoneOffset.UTC);
    static final Duration LINK_TTL = Duration.ofHours(1);

    static final Email ALICE = Email.of("alice@example.com");
    static final Email NEW_ADDRESS = Email.of("alice@new.example");
    static final Email BOB = Email.of("bob@example.com");
    static final PlaintextPassword PASSWORD = PlaintextPassword.of("OldPassword1!");
    static final PlaintextPassword NEW_PASSWORD = PlaintextPassword.of("NewPassword1!");
    static final PasswordResetToken RESET_LINK = new PasswordResetToken("reset-link");
    static final VerificationToken CHANGE_LINK = new VerificationToken("change-link");

    /** Readable instead of safe: the hash shows the password it was made of. */
    static final HashAlgorithmPort HASHING = new HashAlgorithmPort() {
        @Override
        public HashedPassword hash(PlaintextPassword password) {
            return new HashedPassword("hash:" + password.value());
        }

        @Override
        public boolean verify(HashedPassword hash, PlaintextPassword password) {
            return hash.value().equals("hash:" + password.value());
        }
    };

    final FakeTransactions database = new FakeTransactions();
    final FakeUserRepository users = new FakeUserRepository(database, CLOCK);
    final FakeSessionRepository sessions = new FakeSessionRepository(database, CLOCK);
    final FakeEnrolledFactorRepository factors = new FakeEnrolledFactorRepository(database);
    final FakeMailedLinkRepository mailedLinks = new FakeMailedLinkRepository(database, CLOCK);
    /** Who was mailed: only ever what committed. */
    private final List<Email> mailed = new ArrayList<>();
    final InMemoryOutbox<Email> mail = new InMemoryOutbox<>(database, mailed::add);

    final CreatePasswordHash createPasswordHash =
            new CreatePasswordHash(HASHING, PasswordPolicy::withDefaults);
    final SourceThrottle throttle = new SourceThrottle(5, Duration.ofMinutes(15), CLOCK);

    SecurityWorld() {
        users.save(new User(ALICE, HASHING.hash(PASSWORD)));
        users.setPasswordless(ALICE, true);
        sessions.store(SessionTokens.createFor(ALICE,
                new SessionTokensConfig(new RefreshTokenValidityInHours(24), new AccessTokenValidityInHours(1)),
                CLOCK, AccessTokenMintPort.RANDOM));
        factors.enrol(new EnrolledFactor(ALICE, FactorType.TOTP, "authenticator app", 0, "a-secret"));
        mailedLinks.startReset(ALICE, RESET_LINK);
        mailedLinks.startChange(new EmailChange(ALICE, NEW_ADDRESS), CHANGE_LINK);
    }

    /** Everything these scenarios can change, as values that compare. */
    Object state() {
        return List.of(
                Stream.of(ALICE, NEW_ADDRESS, BOB).map(this::stateOf).toList(),
                List.copyOf(mailed));
    }

    private Object stateOf(Email address) {
        return List.of(
                users.findBy(address).map(User::passwordHash),
                users.isPasswordless(address),
                users.isVerified(address),
                sessions.listActiveSessions(address).size(),
                factors.findByUser(address).size(),
                mailedLinks.hasPendingResetFor(address),
                mailedLinks.hasPendingChangeNaming(address));
    }
}
