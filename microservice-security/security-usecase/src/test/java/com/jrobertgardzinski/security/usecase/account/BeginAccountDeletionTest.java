package com.jrobertgardzinski.security.usecase.account;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.password.domain.HashedPassword;
import com.jrobertgardzinski.security.config.account.AccountDeletionConfig;
import com.jrobertgardzinski.security.domain.entity.User;
import com.jrobertgardzinski.security.domain.repository.FakeUserRepository;
import com.jrobertgardzinski.security.domain.vo.AccountClosure;
import io.qameta.allure.Epic;
import io.qameta.allure.Feature;
import net.jqwik.api.Example;
import net.jqwik.api.Label;
import net.jqwik.api.lifecycle.BeforeTry;
import org.mockito.Mockito;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@Epic("Use case")
@Feature("Account deletion saga")
class BeginAccountDeletionTest {

    private static final Email LEAVER = Email.of("leaver@example.com");
    private static final Duration PURGE_TIMEOUT = Duration.ofMinutes(12);

    /** What the use case said to the outside, in order. */
    private static final class RecordingAnnouncer implements ClosureAnnouncer {
        private final List<UUID> announcedSagas = new ArrayList<>();
        private final List<Optional<UserId>> announcedLeavers = new ArrayList<>();
        private final List<Email> goodbyes = new ArrayList<>();

        @Override
        public void announce(AccountClosure closure, UUID sagaId, Optional<UserId> leaver) {
            announcedSagas.add(sagaId);
            announcedLeavers.add(leaver);
        }

        @Override
        public void accountGone(UUID portalCase, Email account) {
            throw new AssertionError("nobody asked yet");
        }

        @Override
        public void accountStays(UUID portalCase, Email account) {
            throw new AssertionError("nobody asked yet");
        }

        @Override
        public void goodbye(Email to) {
            goodbyes.add(to);
        }

        @Override
        public void apology(Email to) {
            throw new AssertionError("beginning never apologises");
        }
    }

    private final Clock clock = Clock.fixed(Instant.parse("2026-09-12T12:00:00Z"), ZoneOffset.UTC);
    private FakeAccountDeletionSagaRepository sagaRepository;
    private RecordingAnnouncer announcer;
    private DeleteAccount deleteAccount;
    private FakeUserRepository userRepository;
    private User leaver;

    @BeforeTry
    void init() {
        sagaRepository = new FakeAccountDeletionSagaRepository();
        announcer = new RecordingAnnouncer();
        deleteAccount = Mockito.mock(DeleteAccount.class);
        userRepository = new FakeUserRepository(clock);
        leaver = userRepository.save(new User(LEAVER, new HashedPassword("hash:old")));
        // what StartAccountDeletion has done by the time the saga begins
        userRepository.markPendingDeletion(LEAVER);
    }

    private BeginAccountDeletion beginAccountDeletion(boolean awaitPortalPurge) {
        return new BeginAccountDeletion(
                sagaRepository,
                announcer,
                deleteAccount,
                userRepository,
                new AccountDeletionConfig(PURGE_TIMEOUT, awaitPortalPurge),
                clock);
    }

    private BeginAccountDeletion beginAccountDeletion() {
        return beginAccountDeletion(true);
    }

    private static AccountClosure closure() {
        return AccountClosure.requestedByOwner(LEAVER);
    }

    @Example
    @Label("Beginning opens the saga and announces the deletion with the leaver's identity")
    void beginning_announces_the_deletion() {
        BeginAccountDeletion.Result result = beginAccountDeletion().execute(closure());

        assertInstanceOf(BeginAccountDeletion.Result.Announced.class, result);
        assertTrue(sagaRepository.isRunning(LEAVER.value()));
        assertEquals(List.of(Optional.of(leaver.id())), announcer.announcedLeavers);
        verify(deleteAccount, never()).execute(any());
    }

    @Example
    @Label("An account this service cannot find is still announced, without an identity")
    void an_unknown_account_is_announced_without_an_identity() {
        Email stranger = Email.of("stranger@example.com");

        beginAccountDeletion().execute(AccountClosure.requestedByOwner(stranger));

        assertEquals(List.of(Optional.empty()), announcer.announcedLeavers);
    }

    @Example
    @Label("A second request for the same address joins the deletion under way instead of announcing another")
    void a_second_request_joins_the_one_under_way() {
        BeginAccountDeletion beginAccountDeletion = beginAccountDeletion();
        beginAccountDeletion.execute(closure());

        BeginAccountDeletion.Result again = beginAccountDeletion.execute(closure());

        assertInstanceOf(BeginAccountDeletion.Result.AlreadyUnderWay.class, again);
        assertEquals(1, announcer.announcedSagas.size(), "one fact for one deletion");
    }

    @Example
    @Label("A deployment with no content services deletes the account at once and says goodbye")
    void without_content_services_the_account_goes_at_once() {
        BeginAccountDeletion.Result result = beginAccountDeletion(false).execute(closure());

        assertInstanceOf(BeginAccountDeletion.Result.DeletedAtOnce.class, result);
        verify(deleteAccount).execute(LEAVER);
        assertEquals(List.of(LEAVER), announcer.goodbyes);
        assertTrue(announcer.announcedSagas.isEmpty(), "there is nobody to announce it to");
        assertFalse(sagaRepository.isRunning(LEAVER.value()), "and no saga to wait on");
    }
}
