package com.jrobertgardzinski.security.orchestration.account;

import com.jrobertgardzinski.security.domain.vo.token.AccessToken;
import com.jrobertgardzinski.email.config.BlockedDomains;
import com.jrobertgardzinski.email.config.EmailPolicy;
import com.jrobertgardzinski.email.domain.DomainPart;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.security.domain.vo.StepUpAction;
import com.jrobertgardzinski.email.domain.NormalizedEmail;
import com.jrobertgardzinski.email.policy.AdmitEmail;
import com.jrobertgardzinski.security.usecase.verification.EmailVerificationNotifier;
import com.jrobertgardzinski.security.usecase.mfa.SessionElevation;
import com.jrobertgardzinski.security.usecase.registration.RegistrationNoticeNotifier;
import com.jrobertgardzinski.security.domain.repository.MailedLinkRepository;
import com.jrobertgardzinski.security.domain.repository.UserRepository;
import io.qameta.allure.Epic;
import io.qameta.allure.Feature;
import net.jqwik.api.Example;
import net.jqwik.api.Label;
import net.jqwik.api.lifecycle.BeforeTry;
import org.mockito.Mockito;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

@Epic("Use case")
@Feature("Change email")
class RequestEmailChangeTest {

    private static final Caller CURRENT = new Caller(Email.of("user@example.com"));
    private static final Email NEW = Email.of("new@example.com");
    private static final Email BLOCKED = Email.of("user@blocked.example");
    /** The deployment's policy for every example here: one blocked domain, no other rule. */
    private static final EmailPolicy EMAIL_POLICY = new EmailPolicy(
            new BlockedDomains(Set.of(DomainPart.of("blocked.example"))), null, null);

    private static final String ACCESS_TOKEN = "the-access-token";

    private UserRepository userRepository;
    private MailedLinkRepository mailedLinkRepository;
    private EmailVerificationNotifier notifier;
    private SessionElevation sessionElevation;
    private RegistrationNoticeNotifier registrationNoticeNotifier;
    private RequestEmailChange requestEmailChange;

    @BeforeTry
    void init() {
        userRepository = Mockito.mock(UserRepository.class);
        mailedLinkRepository = Mockito.mock(MailedLinkRepository.class);
        notifier = Mockito.mock(EmailVerificationNotifier.class);
        // the port's own reading of the token is real; only what it holds is stubbed
        sessionElevation = Mockito.mock(SessionElevation.class, Mockito.CALLS_REAL_METHODS);
        registrationNoticeNotifier = Mockito.mock(RegistrationNoticeNotifier.class);
        // the caller of these examples has just stepped up for this action, unless one says otherwise
        Mockito.when(sessionElevation.consume(ACCESS_TOKEN, StepUpAction.CHANGE_EMAIL)).thenReturn(true);
        requestEmailChange = new RequestEmailChange(
                userRepository, mailedLinkRepository, notifier, new AdmitEmail(EMAIL_POLICY),
                sessionElevation, registrationNoticeNotifier);
    }

    @Example
    @Label("A free new address starts the change and e-mails a link")
    void free_address_starts_the_change() {
        Mockito.when(userRepository.existsBy(NormalizedEmail.of(NEW))).thenReturn(false);

        assertInstanceOf(
                RequestEmailChange.Result.Requested.class,
                requestEmailChange.execute(new RequestEmailChange.Input(() -> CURRENT, () -> new AccessToken(ACCESS_TOKEN), () -> NEW)));
        Mockito.verify(mailedLinkRepository).startChange(Mockito.any(), Mockito.any());
        Mockito.verify(notifier).sendVerificationLink(Mockito.eq(NEW), Mockito.any());
    }

    @Example
    @Label("An address the deployment does not admit is refused before anything else is asked")
    void the_email_policy_guards_the_change_too() {
        RequestEmailChange.Result result = requestEmailChange.execute(new RequestEmailChange.Input(() -> CURRENT, () -> new AccessToken(ACCESS_TOKEN), () -> BLOCKED));

        RequestEmailChange.Result.Rejected rejected =
                assertInstanceOf(RequestEmailChange.Result.Rejected.class, result);
        assertEquals(java.util.List.of(com.jrobertgardzinski.email.domain.EmailError.DOMAIN_BLOCKED), rejected.emailErrors());
        // a closed shop that only checks at registration is not closed: the account could walk out
        // through a change, taking its roles, factors and federated links with it
        Mockito.verify(mailedLinkRepository, Mockito.never()).startChange(Mockito.any(), Mockito.any());
        Mockito.verify(notifier, Mockito.never()).sendVerificationLink(Mockito.any(), Mockito.any());
        Mockito.verifyNoInteractions(userRepository);
    }

    @Example
    @Label("A taken new address is refused quietly: no link, and the address owner is told by mail")
    void taken_address_is_refused() {
        Mockito.when(userRepository.existsBy(NormalizedEmail.of(NEW))).thenReturn(true);

        assertInstanceOf(
                RequestEmailChange.Result.EmailTaken.class,
                requestEmailChange.execute(new RequestEmailChange.Input(() -> CURRENT, () -> new AccessToken(ACCESS_TOKEN), () -> NEW)));
        Mockito.verify(mailedLinkRepository, Mockito.never()).startChange(Mockito.any(), Mockito.any());
        Mockito.verify(notifier, Mockito.never()).sendVerificationLink(Mockito.any(), Mockito.any());
        Mockito.verify(registrationNoticeNotifier).sendAlreadyRegistered(NEW);
    }

    @Example
    @Label("Without a fresh step-up for this action nothing is asked of the address and nothing is written")
    void the_change_needs_a_fresh_step_up() {
        RequestEmailChange.Result.StepUpRequired noElevation = assertInstanceOf(
                RequestEmailChange.Result.StepUpRequired.class,
                requestEmailChange.execute(new RequestEmailChange.Input(() -> CURRENT, () -> new AccessToken("a-token-that-did-not-step-up"), () -> NEW)));
        RequestEmailChange.Result.StepUpRequired noToken = assertInstanceOf(
                RequestEmailChange.Result.StepUpRequired.class,
                requestEmailChange.execute(new RequestEmailChange.Input(() -> CURRENT, () -> new AccessToken(null), () -> NEW)));

        assertEquals(StepUpAction.CHANGE_EMAIL, noElevation.action());
        assertEquals(StepUpAction.CHANGE_EMAIL, noToken.action());
        Mockito.verifyNoInteractions(userRepository, mailedLinkRepository, notifier, registrationNoticeNotifier);
    }

    @Example
    @Label("An address that cannot be constructed is said before the one-shot elevation is spent")
    void a_typo_does_not_cost_the_step_up() {
        assertInstanceOf(
                RequestEmailChange.Result.InvalidEmail.class,
                requestEmailChange.execute(new RequestEmailChange.Input(() -> CURRENT, () -> new AccessToken(ACCESS_TOKEN), () -> Email.of("not-an-address"))));

        Mockito.verifyNoInteractions(sessionElevation);
    }
}
