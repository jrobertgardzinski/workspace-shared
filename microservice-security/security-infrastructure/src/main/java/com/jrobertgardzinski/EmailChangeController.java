package com.jrobertgardzinski;

import com.jrobertgardzinski.security.application.TransactionBoundary;

import com.jrobertgardzinski.security.domain.vo.StepUpAction;


import com.jrobertgardzinski.email.config.EmailPolicy;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.security.system.account.RequestEmailChange;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import io.micronaut.http.annotation.Post;

import java.util.Map;

/**
 * HTTP entry point to start an email change. Protected: {@link AuthorizationFilter} has authorized
 * the access token and published the caller's current email; here we request a change to the new
 * address, which e-mails a verification link there (confirmed separately, pre-login).
 *
 * <p>Same anti-enumeration stance as {@code /register}: a taken address answers exactly like a
 * fresh request, and the OWNER of that address learns by mail that someone tried to use it. A
 * signed-in caller probing addresses gets nothing the anonymous one would not.
 */
// controllers do blocking work (JDBC, the mail service's HTTP client) — keep it off the event loop
@ExecuteOn(TaskExecutors.BLOCKING)
@Controller("/account/email")
final class EmailChangeController {

    private final RequestEmailChange requestEmailChange;
    private final TransactionBoundary transactionBoundary;
    private final com.jrobertgardzinski.security.system.registration.RegistrationNoticeNotifier noticeNotifier;
    private final StepUpGuard stepUpGuard;
    private final EmailPolicy emailPolicy;

    EmailChangeController(RequestEmailChange requestEmailChange, TransactionBoundary transactionBoundary,
                          com.jrobertgardzinski.security.system.registration.RegistrationNoticeNotifier noticeNotifier,
                          StepUpGuard stepUpGuard, EmailPolicy emailPolicy) {
        this.requestEmailChange = requestEmailChange;
        this.transactionBoundary = transactionBoundary;
        this.noticeNotifier = noticeNotifier;
        this.stepUpGuard = stepUpGuard;
        this.emailPolicy = emailPolicy;
    }

    @Post(value = "/request", consumes = MediaType.APPLICATION_JSON, produces = MediaType.APPLICATION_JSON)
    HttpResponse<?> request(HttpRequest<?> request, @Body Map<String, Object> body) {
        // moving the address moves the account, and the confirmation lands in the NEW mailbox — so
        // a thief with a live session could walk off with the whole account and the owner would
        // learn about it from a notice. Guarded where the change STARTS; the confirmation itself
        // still needs the token mailed to that new address.
        // the body is read BEFORE the guard, which SPENDS a one-shot elevation: a typo in the new
        // address used to cost the whole step-up chain and then answer 400 (HTTP-10)
        Caller caller = RequestCaller.of(request);
        Email newEmail;
        try {
            newEmail = Email.of(JsonBody.text(body, "newEmail"));
        } catch (IllegalArgumentException invalid) {
            return HttpResponse.badRequest().body(Map.of("status", "INVALID_EMAIL"));
        }
        java.util.Optional<HttpResponse<Map<String, Object>>> stepUp =
                stepUpGuard.requireElevation(request, StepUpAction.CHANGE_EMAIL);
        if (stepUp.isPresent()) {
            return stepUp.get();
        }
        RequestEmailChange.Result result = transactionBoundary.execute(
                () -> requestEmailChange.execute(caller, newEmail));
        return switch (result) {
            case RequestEmailChange.Result.Requested ignored ->
                    HttpResponse.accepted().body(Map.of("status", "EMAIL_CHANGE_LINK_SENT"));
            // the policy's refusal is NOT quiet: it is about the address the caller typed, not
            // about who else holds it, so it says which rule was broken — exactly as /register does
            case RequestEmailChange.Result.Rejected rejected ->
                    HttpResponse.unprocessableEntity().body(Map.of(
                            "emailErrors",
                            SecurityController.emailErrors(rejected.emailErrors(), emailPolicy)));
            case RequestEmailChange.Result.EmailTaken ignored -> {
                // quiet refusal: the wire looks like a fresh request; the address owner is told by mail
                transactionBoundary.execute(() -> {
                    noticeNotifier.sendAlreadyRegistered(newEmail);
                    return null;
                });
                yield HttpResponse.accepted().body(Map.of("status", "EMAIL_CHANGE_LINK_SENT"));
            }
        };
    }
}
