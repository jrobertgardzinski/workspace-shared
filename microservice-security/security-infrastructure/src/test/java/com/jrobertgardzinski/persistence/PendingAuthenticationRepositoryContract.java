package com.jrobertgardzinski.persistence;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.security.domain.entity.EnrolledFactor;
import com.jrobertgardzinski.security.domain.repository.EnrolledFactorRepository;
import com.jrobertgardzinski.security.domain.vo.FactorType;
import com.jrobertgardzinski.security.domain.vo.IpAddress;
import com.jrobertgardzinski.security.domain.vo.Source;
import com.jrobertgardzinski.security.usecase.mfa.Challenge;
import com.jrobertgardzinski.security.usecase.mfa.PendingAuthentication;
import com.jrobertgardzinski.security.usecase.mfa.PendingAuthenticationRepository;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What BOTH {@link PendingAuthenticationRepository} adapters must do: the table that production
 * runs on (V3) and the in-memory twin every database-less test runs on. The two are only worth
 * having side by side while they answer the same questions the same way, and this is where that is
 * checked — the shape {@code AccountDeletionSagaRepositoryContract} set.
 *
 * <p>The factors a chain names are enrolled first, through the factor port the store is given:
 * the table keeps references and reads the factors back, so a chain over factors nobody enrolled is
 * not one it can serve (and not one this service ever opens).
 *
 * <p>Expiry is stated once for both: past its window a ticket is as good as absent — on read for
 * the table, after its sweeper for the twin, which is why each check takes the twin's sweep.
 */
public final class PendingAuthenticationRepositoryContract {

    private static final int ATTEMPTS = 5;

    private PendingAuthenticationRepositoryContract() {
    }

    public static void aChainComesBackAsItWasOpened(PendingAuthenticationRepository store,
                                                    EnrolledFactorRepository factors, MovableClock clock) {
        Email user = someone("opened");
        EnrolledFactor totp = new EnrolledFactor(user, FactorType.TOTP, "authenticator app", 0, "JBSWY3DPEHPK3PXP");
        EnrolledFactor mail = new EnrolledFactor(user, FactorType.EMAIL_CODE, "e-mail code", 1, user.value());
        factors.enrol(totp);
        factors.enrol(mail);
        LocalDateTime now = LocalDateTime.now(clock);
        // owed in an order of the chain's own, not the order of enrolment: the order is the chain's
        PendingAuthentication chain = new PendingAuthentication(user,
                Optional.of(new Source(IpAddress.of("198.51.100.20"), "contract-agent/1.0")),
                List.of(mail, totp), Challenge.secret("the-code-hash", now.plusMinutes(5)),
                ATTEMPTS, now.plusMinutes(10));

        String ticket = store.open(chain);

        assertThat(ticket).as("the ticket is what the client holds").isNotBlank();
        assertThat(store.open(chain)).as("every chain opened is a ticket of its own").isNotEqualTo(ticket);
        PendingAuthentication found = store.find(ticket).orElseThrow();
        assertThat(found).as("the chain, its factors in its order, its challenge and its count").isEqualTo(chain);
        assertThat(found.source().orElseThrow().userAgent())
                .as("Source compares by address alone, and the agent is forensics worth keeping")
                .isEqualTo("contract-agent/1.0");
        assertThat(store.find("a-ticket-nobody-was-given")).isEmpty();
    }

    /** A step-up runs through the same record with no sign-in behind it and, for TOTP, no challenge. */
    public static void aChainWithNoSourceAndNoChallengeStaysThatWay(PendingAuthenticationRepository store,
                                                                   EnrolledFactorRepository factors,
                                                                   MovableClock clock) {
        Email user = someone("bare");
        EnrolledFactor totp = new EnrolledFactor(user, FactorType.TOTP, "authenticator app", 0, "JBSWY3DPEHPK3PXP");
        factors.enrol(totp);
        PendingAuthentication chain = new PendingAuthentication(user, Optional.empty(), List.of(totp), null,
                ATTEMPTS, LocalDateTime.now(clock).plusMinutes(10));

        PendingAuthentication found = store.find(store.open(chain)).orElseThrow();

        assertThat(found.source()).as("empty means 'not a sign-in attempt', not a missing value").isEmpty();
        assertThat(found.challenge()).as("a possession factor carries no challenge").isEmpty();
        assertThat(found).isEqualTo(chain);
    }

    public static void aChangeIsWrittenBackAndAClosedTicketIsGone(PendingAuthenticationRepository store,
                                                                  EnrolledFactorRepository factors,
                                                                  MovableClock clock) {
        Email user = someone("changed");
        EnrolledFactor mail = new EnrolledFactor(user, FactorType.EMAIL_CODE, "e-mail code", 0, user.value());
        EnrolledFactor sms = new EnrolledFactor(user, FactorType.SMS_CODE, "SMS code", 1, "+48500100200");
        factors.enrol(mail);
        factors.enrol(sms);
        LocalDateTime now = LocalDateTime.now(clock);
        PendingAuthentication chain = new PendingAuthentication(user, Optional.empty(), List.of(mail, sms),
                Challenge.secret("first-code", now.plusMinutes(5)), ATTEMPTS, now.plusMinutes(10));
        String ticket = store.open(chain);

        Optional<PendingAuthentication> afterMiss = store.update(ticket, PendingAuthentication::afterWrongProof);
        assertThat(afterMiss).as("update answers with what is now stored")
                .hasValueSatisfying(stored -> assertThat(stored.attemptsLeft()).isEqualTo(ATTEMPTS - 1));
        assertThat(store.find(ticket).orElseThrow().attemptsLeft()).isEqualTo(ATTEMPTS - 1);

        // the first factor passed: the chain moves on to the next, with a fresh challenge and count
        PendingAuthentication advanced = new PendingAuthentication(user, Optional.empty(), List.of(sms),
                Challenge.secret("second-code", now.plusMinutes(6)), ATTEMPTS, chain.expiresAt());
        store.replace(ticket, advanced);
        assertThat(store.find(ticket)).contains(advanced);

        assertThat(store.update("a-ticket-nobody-was-given", PendingAuthentication::afterWrongProof))
                .as("nothing to change is nothing changed").isEmpty();
        assertThat(store.find("a-ticket-nobody-was-given")).as("and nothing created").isEmpty();

        store.close(ticket);
        assertThat(store.find(ticket)).as("a closed ticket is gone").isEmpty();
        assertThat(store.update(ticket, PendingAuthentication::afterWrongProof)).isEmpty();
        store.close(ticket);   // closing twice is not an error: a completed chain and a spent one both close
    }

    public static void aTicketPastItsWindowIsAsGoodAsAbsent(PendingAuthenticationRepository store,
                                                            EnrolledFactorRepository factors,
                                                            MovableClock clock, Runnable twinsSweep) {
        Email user = someone("expired");
        EnrolledFactor mail = new EnrolledFactor(user, FactorType.EMAIL_CODE, "e-mail code", 0, user.value());
        factors.enrol(mail);
        LocalDateTime now = LocalDateTime.now(clock);
        String ticket = store.open(new PendingAuthentication(user, Optional.empty(), List.of(mail),
                Challenge.secret("code", now.plusMinutes(5)), ATTEMPTS, now.plusMinutes(10)));

        clock.advance(Duration.ofMinutes(9));
        twinsSweep.run();
        assertThat(store.find(ticket)).as("inside the window the chain is served").isPresent();

        clock.advance(Duration.ofMinutes(2));
        twinsSweep.run();
        assertThat(store.find(ticket)).as("past it, nobody can act on it").isEmpty();
        assertThat(store.update(ticket, PendingAuthentication::afterWrongProof)).isEmpty();
    }

    /**
     * Twenty wrong proofs presented at once spend twenty attempts: the counter is the cap on
     * guessing a factor, and read-change-write across three calls let them all spend the same one.
     */
    public static void twentyProofsAtOnceSpendTwentyAttempts(PendingAuthenticationRepository store,
                                                             EnrolledFactorRepository factors,
                                                             MovableClock clock) throws InterruptedException {
        Email user = someone("raced");
        EnrolledFactor mail = new EnrolledFactor(user, FactorType.EMAIL_CODE, "e-mail code", 0, user.value());
        factors.enrol(mail);
        LocalDateTime now = LocalDateTime.now(clock);
        String ticket = store.open(new PendingAuthentication(user, Optional.empty(), List.of(mail),
                Challenge.secret("code", now.plusMinutes(5)), ATTEMPTS, now.plusMinutes(10)));

        Racing.winnersOf(20, () -> store.update(ticket, PendingAuthentication::afterWrongProof).isPresent());

        assertThat(store.find(ticket).orElseThrow().attemptsLeft())
                .as("every proof must cost an attempt of its own")
                .isEqualTo(ATTEMPTS - 20);
    }

    static Email someone(String what) {
        return Email.of(what + "-" + UUID.randomUUID() + "@example.com");
    }
}
