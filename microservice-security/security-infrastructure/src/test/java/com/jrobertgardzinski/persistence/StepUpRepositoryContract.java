package com.jrobertgardzinski.persistence;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.security.domain.entity.EnrolledFactor;
import com.jrobertgardzinski.security.domain.repository.EnrolledFactorRepository;
import com.jrobertgardzinski.security.domain.vo.FactorType;
import com.jrobertgardzinski.security.domain.vo.StepUpAction;
import com.jrobertgardzinski.security.usecase.mfa.ChainTickets;
import com.jrobertgardzinski.security.usecase.mfa.Challenge;
import com.jrobertgardzinski.security.usecase.mfa.PendingAuthentication;
import com.jrobertgardzinski.security.usecase.mfa.StepUpRepository;
import com.jrobertgardzinski.security.usecase.mfa.StepUpRepository.StepUpPending;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What BOTH {@link StepUpRepository} adapters must do — the sign-in contract's twin
 * ({@link PendingAuthenticationRepositoryContract} says why there is one), plus the two things a
 * step-up holds beyond its chain: the session to elevate and the action it is for. Those must come
 * back exactly, through every change the chain goes through, or the elevation lands on the wrong
 * session or unlocks the wrong action.
 */
public final class StepUpRepositoryContract {

    private static final int ATTEMPTS = 5;

    private StepUpRepositoryContract() {
    }

    public static void aStepUpComesBackWithItsSessionAndItsAction(StepUpRepository store,
                                                                  EnrolledFactorRepository factors,
                                                                  MovableClock clock) {
        Email user = PendingAuthenticationRepositoryContract.someone("step-up");
        EnrolledFactor totp = new EnrolledFactor(user, FactorType.TOTP, "authenticator app", 0, "JBSWY3DPEHPK3PXP");
        factors.enrol(totp);
        String accessToken = "access-" + UUID.randomUUID();
        StepUpPending pending = new StepUpPending(user, accessToken, StepUpAction.DELETE_ACCOUNT,
                new PendingAuthentication(user, Optional.empty(), List.of(totp), null, ATTEMPTS,
                        LocalDateTime.now(clock).plusMinutes(10)));

        String ticket = store.open(pending);

        assertThat(ticket).isNotBlank();
        assertThat(store.find(ticket)).contains(pending);
        assertThat(store.find("a-ticket-nobody-was-given")).isEmpty();
    }

    /**
     * The chain behind a step-up changes through {@link StepUpRepository#chains()}, which is what
     * {@code PresentProof} is handed: a miss, an advance, a close — and the session and the action
     * stay what the ticket was opened for.
     */
    public static void theChainChangesAndTheSessionStays(StepUpRepository store,
                                                         EnrolledFactorRepository factors,
                                                         MovableClock clock) {
        Email user = PendingAuthenticationRepositoryContract.someone("step-up-chain");
        EnrolledFactor mail = new EnrolledFactor(user, FactorType.EMAIL_CODE, "e-mail code", 0, user.value());
        EnrolledFactor totp = new EnrolledFactor(user, FactorType.TOTP, "authenticator app", 1, "JBSWY3DPEHPK3PXP");
        factors.enrol(mail);
        factors.enrol(totp);
        LocalDateTime now = LocalDateTime.now(clock);
        String accessToken = "access-" + UUID.randomUUID();
        PendingAuthentication chain = new PendingAuthentication(user, Optional.empty(), List.of(mail, totp),
                Challenge.secret("code-hash", now.plusMinutes(5)), ATTEMPTS, now.plusMinutes(10));
        String ticket = store.open(new StepUpPending(user, accessToken, StepUpAction.ADMIN_ROLES, chain));
        ChainTickets chains = store.chains();

        assertThat(chains.update(ticket, PendingAuthentication::afterWrongProof))
                .hasValueSatisfying(stored -> assertThat(stored.attemptsLeft()).isEqualTo(ATTEMPTS - 1));

        PendingAuthentication advanced = new PendingAuthentication(user, Optional.empty(), List.of(totp), null,
                ATTEMPTS, chain.expiresAt());
        chains.replace(ticket, advanced);

        StepUpPending afterTheAdvance = store.find(ticket).orElseThrow();
        assertThat(afterTheAdvance.chain()).isEqualTo(advanced);
        assertThat(afterTheAdvance.accessToken()).as("the session the ticket was opened for").isEqualTo(accessToken);
        assertThat(afterTheAdvance.action()).as("and the action it elevates").isEqualTo(StepUpAction.ADMIN_ROLES);
        assertThat(afterTheAdvance.email()).isEqualTo(user);

        StepUpPending replaced = new StepUpPending(user, accessToken, StepUpAction.ADMIN_ROLES, chain);
        store.replace(ticket, replaced);
        assertThat(store.find(ticket)).contains(replaced);

        chains.close(ticket);
        assertThat(store.find(ticket)).isEmpty();
        assertThat(chains.find(ticket)).isEmpty();
        assertThat(chains.update(ticket, PendingAuthentication::afterWrongProof)).isEmpty();
    }

    public static void aStepUpPastItsWindowIsAsGoodAsAbsent(StepUpRepository store,
                                                            EnrolledFactorRepository factors,
                                                            MovableClock clock, Runnable twinsSweep) {
        Email user = PendingAuthenticationRepositoryContract.someone("step-up-expired");
        EnrolledFactor totp = new EnrolledFactor(user, FactorType.TOTP, "authenticator app", 0, "JBSWY3DPEHPK3PXP");
        factors.enrol(totp);
        String ticket = store.open(new StepUpPending(user, "access-" + UUID.randomUUID(),
                StepUpAction.DELETE_ACCOUNT, new PendingAuthentication(user, Optional.empty(), List.of(totp),
                null, ATTEMPTS, LocalDateTime.now(clock).plusMinutes(10))));

        clock.advance(Duration.ofMinutes(9));
        twinsSweep.run();
        assertThat(store.find(ticket)).isPresent();

        clock.advance(Duration.ofMinutes(2));
        twinsSweep.run();
        assertThat(store.find(ticket)).as("a step-up abandoned after the password step").isEmpty();
        assertThat(store.chains().update(ticket, PendingAuthentication::afterWrongProof)).isEmpty();
    }

    /** The cap on guessing a step-up's factor, as at sign-in. */
    public static void twentyProofsAtOnceSpendTwentyAttempts(StepUpRepository store,
                                                             EnrolledFactorRepository factors,
                                                             MovableClock clock) throws InterruptedException {
        Email user = PendingAuthenticationRepositoryContract.someone("step-up-raced");
        EnrolledFactor mail = new EnrolledFactor(user, FactorType.EMAIL_CODE, "e-mail code", 0, user.value());
        factors.enrol(mail);
        LocalDateTime now = LocalDateTime.now(clock);
        String ticket = store.open(new StepUpPending(user, "access-" + UUID.randomUUID(), StepUpAction.DELETE_ACCOUNT,
                new PendingAuthentication(user, Optional.empty(), List.of(mail),
                        Challenge.secret("code", now.plusMinutes(5)), ATTEMPTS, now.plusMinutes(10))));
        ChainTickets chains = store.chains();

        Racing.winnersOf(20, () -> chains.update(ticket, PendingAuthentication::afterWrongProof).isPresent());

        assertThat(store.find(ticket).orElseThrow().chain().attemptsLeft())
                .as("every proof must cost an attempt of its own")
                .isEqualTo(ATTEMPTS - 20);
    }
}
