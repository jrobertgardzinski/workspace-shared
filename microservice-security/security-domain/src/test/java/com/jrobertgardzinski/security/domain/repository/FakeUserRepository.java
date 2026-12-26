package com.jrobertgardzinski.security.domain.repository;

import java.time.LocalDateTime;
import java.time.Clock;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.orchestration.test.database.InMemoryTable;
import com.jrobertgardzinski.security.domain.vo.token.VerificationToken;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.email.domain.NormalizedEmail;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.security.domain.entity.User;
import com.jrobertgardzinski.security.domain.vo.Role;

import java.util.Map;
import java.util.Optional;

/**
 * Keyed by email value (string) so lookups don't depend on Email's identity.
 *
 * <p>It rolls back with the database it is given: its rows lie in {@link InMemoryTable}s, a set
 * being a table whose value is {@link Boolean#TRUE}.
 */
public final class FakeUserRepository implements UserRepository {

    private final InMemoryTable<String, Boolean> pendingDeletion;
    private final InMemoryTable<String, User> byEmail;
    private final InMemoryTable<String, User> byNormalizedEmail;

    // raw token values as keys (test scope, so no hashing)
    private final InMemoryTable<String, String> pendingTokenByEmail;
    private final InMemoryTable<String, LocalDateTime> requestedAtByEmail;
    private final InMemoryTable<String, Boolean> verifiedByEmail;
    private final InMemoryTable<String, Boolean> passwordless;
    /** Insertion-ordered so the links answer in the order they were made. */
    private final InMemoryTable<String, String> emailByFederatedIdentity;
    private final Clock clock;

    public FakeUserRepository(FakeTransactions database, Clock clock) {
        this.pendingDeletion = new InMemoryTable<>(database);
        this.byEmail = new InMemoryTable<>(database);
        this.byNormalizedEmail = new InMemoryTable<>(database);
        this.pendingTokenByEmail = new InMemoryTable<>(database);
        this.requestedAtByEmail = new InMemoryTable<>(database);
        this.verifiedByEmail = new InMemoryTable<>(database);
        this.passwordless = new InMemoryTable<>(database);
        this.emailByFederatedIdentity = new InMemoryTable<>(database);
        this.clock = clock;
    }

    public FakeUserRepository(Clock clock) {
        this(new FakeTransactions(), clock);
    }

    /** For the tests that do not look at dates. */
    public FakeUserRepository() {
        this(Clock.systemUTC());
    }

    @Override
    public java.util.List<User> findAllBy(java.util.Collection<UserId> ids) {
        return byEmail.all().stream().filter(user -> ids.contains(user.id())).toList();
    }

    @Override
    public Optional<User> findBy(Email email) {
        return byEmail.find(email.value());
    }

    @Override
    public boolean existsBy(NormalizedEmail normalizedEmail) {
        return byNormalizedEmail.find(normalizedEmail.value()).isPresent();
    }

    /** Refuses a taken address exactly as both production adapters do (see {@code UserRepository#save}). */
    @Override
    public User save(User user) {
        if (byEmail.find(user.email().value()).isPresent()
                || byNormalizedEmail.find(user.normalizedEmail().value()).isPresent()) {
            throw new com.jrobertgardzinski.security.domain.repository.EmailAlreadyTakenException();
        }
        byEmail.put(user.email().value(), user);
        byNormalizedEmail.put(user.normalizedEmail().value(), user);
        return user;
    }

    @Override
    public void updatePassword(Email email, com.jrobertgardzinski.password.domain.HashedPassword passwordHash) {
        byEmail.find(email.value()).ifPresent(existing -> {
            User updated = new User(existing.id(), existing.email(), passwordHash, existing.normalizedEmail(), existing.roles());
            byEmail.put(email.value(), updated);
            byNormalizedEmail.put(existing.normalizedEmail().value(), updated);
        });
    }

    @Override
    public void updateEmail(Email currentEmail, Email newEmail) {
        Optional<User> existing = byEmail.find(currentEmail.value());
        byEmail.remove(currentEmail.value());
        existing.ifPresent(user -> {
            byNormalizedEmail.remove(user.normalizedEmail().value());
            User moved = new User(user.id(), newEmail, user.passwordHash(), NormalizedEmail.of(newEmail), user.roles());
            byEmail.put(newEmail.value(), moved);
            byNormalizedEmail.put(moved.normalizedEmail().value(), moved);
        });
        if (passwordless.find(currentEmail.value()).isPresent()) {
            passwordless.remove(currentEmail.value());
            passwordless.put(newEmail.value(), Boolean.TRUE);
        }
        emailByFederatedIdentity.snapshot().forEach((key, email) -> {
            if (currentEmail.value().equals(email)) {
                emailByFederatedIdentity.put(key, newEmail.value());
            }
        });
        forgetVerification(currentEmail);
    }

    private void forgetVerification(Email email) {
        pendingTokenByEmail.remove(email.value());
        requestedAtByEmail.remove(email.value());
        verifiedByEmail.remove(email.value());
    }

    @Override
    public void deleteByEmail(Email email) {
        passwordless.remove(email.value());
        emailByFederatedIdentity.snapshot().forEach((key, linked) -> {
            if (email.value().equals(linked)) {
                emailByFederatedIdentity.remove(key);
            }
        });
        forgetVerification(email);
        Optional<User> removed = byEmail.find(email.value());
        byEmail.remove(email.value());
        removed.ifPresent(user -> byNormalizedEmail.remove(user.normalizedEmail().value()));
        pendingDeletion.remove(email.value());
    }

    @Override
    public void markPendingDeletion(Email email) {
        pendingDeletion.put(email.value(), Boolean.TRUE);
    }

    @Override
    public void clearPendingDeletion(Email email) {
        pendingDeletion.remove(email.value());
    }

    @Override
    public boolean isPendingDeletion(Email email) {
        return pendingDeletion.find(email.value()).isPresent();
    }


    @Override
    public void setRoles(Email email, java.util.Set<Role> roles) {
        byEmail.find(email.value()).ifPresent(existing -> {
            User updated = new User(existing.id(), existing.email(), existing.passwordHash(),
                    existing.normalizedEmail(), roles);
            byEmail.put(email.value(), updated);
            byNormalizedEmail.put(updated.normalizedEmail().value(), updated);
        });
    }

    @Override
    public int countAdmins() {
        return (int) byEmail.all().stream().filter(user -> user.hasRole(Role.ADMIN)).count();
    }

    @Override
    public void startVerification(Email email, VerificationToken token) {
        pendingTokenByEmail.put(email.value(), token.value());
        requestedAtByEmail.put(email.value(), LocalDateTime.now(clock));
        verifiedByEmail.put(email.value(), false);
    }

    @Override
    public Optional<PendingVerification> completeVerification(VerificationToken token) {
        return pendingTokenByEmail.snapshot().entrySet().stream()
                .filter(e -> e.getValue().equals(token.value()))
                .map(Map.Entry::getKey)
                .findFirst()
                .map(email -> {
                    verifiedByEmail.put(email, true);
                    pendingTokenByEmail.remove(email);
                    LocalDateTime requestedAt = requestedAtByEmail.find(email).orElse(null);
                    requestedAtByEmail.remove(email);
                    return new PendingVerification(Email.of(email), requestedAt);
                });
    }

    @Override
    public void markVerified(Email email) {
        pendingTokenByEmail.remove(email.value());
        requestedAtByEmail.remove(email.value());
        verifiedByEmail.put(email.value(), true);
    }

    @Override
    public boolean isVerified(Email email) {
        return verifiedByEmail.find(email.value()).orElse(false);
    }

    @Override
    public boolean isPasswordless(Email email) {
        return passwordless.find(email.value()).isPresent();
    }

    @Override
    public void setPasswordless(Email email, boolean value) {
        if (value) {
            passwordless.put(email.value(), Boolean.TRUE);
        } else {
            passwordless.remove(email.value());
        }
    }

    @Override
    public Optional<Email> findEmailByFederatedIdentity(String provider, String subject) {
        return emailByFederatedIdentity.find(provider + "|" + subject).map(Email::of);
    }

    @Override
    public void linkFederatedIdentity(String provider, String subject, Email userEmail) {
        emailByFederatedIdentity.put(provider + "|" + subject, userEmail.value());
    }

    /** How many identities still open this account — the reader a closure asserts on. */
    public int countLinksOf(Email userEmail) {
        return (int) emailByFederatedIdentity.all().stream().filter(userEmail.value()::equals).count();
    }
}
