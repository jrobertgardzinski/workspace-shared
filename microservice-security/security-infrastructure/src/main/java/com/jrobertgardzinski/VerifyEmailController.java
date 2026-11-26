package com.jrobertgardzinski;

import com.jrobertgardzinski.security.application.verification.VerificationService;
import com.jrobertgardzinski.security.usecase.verification.RequestEmailVerification;
import com.jrobertgardzinski.security.usecase.verification.VerifyEmail;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import io.micronaut.http.annotation.Post;

import java.util.Map;

/**
 * HTTP entry points for e-mail verification, driving the {@code RequestEmailVerification} and
 * {@code VerifyEmail} use cases. Public (pre-login): {@code POST /verify-email/request} mails a
 * link, {@code POST /verify-email} confirms the token from that link. The request side is
 * throttled per source (429 + Retry-After) — it mints tokens and sends mails, so unthrottled it
 * is a mail-bomb aimed at any address the caller types in.
 */
// controllers do blocking work (JDBC, the mail service's HTTP client) — keep it off the event loop
@ExecuteOn(TaskExecutors.BLOCKING)
@Controller("/verify-email")
class VerifyEmailController {

    private final VerificationService verificationService;
    private final ClientIpResolver clientIpResolver;

    VerifyEmailController(VerificationService verificationService, ClientIpResolver clientIpResolver) {
        this.verificationService = verificationService;
        this.clientIpResolver = clientIpResolver;
    }

    @Post(value = "/request", consumes = MediaType.APPLICATION_JSON, produces = MediaType.APPLICATION_JSON)
    @InTransaction
    HttpResponse<?> request(HttpRequest<?> httpRequest, @Body Map<String, Object> body) {
        RequestEmailVerification.Result result = verificationService.requestLink(
                JsonBody.text(body, "email"),
                clientIpResolver.resolve(httpRequest).value());
        return switch (result) {
            // One answer for all three, so that nobody can probe who is registered or verified
            // here. A malformed address must be just as quiet: a different answer for it would be
            // a different answer for SOME inputs, and it used to be the loudest one of all — a 500
            // quoting the domain back at the caller.
            case RequestEmailVerification.Result.LinkSent _, RequestEmailVerification.Result.AlreadyVerified _,
                 RequestEmailVerification.Result.UnreadableEmail _ ->
                    HttpResponse.accepted().body(Map.of("status", "VERIFICATION_LINK_SENT"));
            case RequestEmailVerification.Result.Throttled throttled ->
                    HttpResponse.status(HttpStatus.TOO_MANY_REQUESTS)
                            .header("Retry-After", String.valueOf(throttled.retryAfterSeconds()))
                            .body(Refusal.alsoAsError("TOO_MANY_VERIFICATION_REQUESTS"));
            // what the edge has always said to input it cannot read; the resolver hands over an
            // address it built itself, so this is not expected to be reached
            case RequestEmailVerification.Result.UnreadableIpAddress _ ->
                    HttpResponse.badRequest(Map.of("status", "BAD_REQUEST"));
        };
    }

    @Post(consumes = MediaType.APPLICATION_JSON, produces = MediaType.APPLICATION_JSON)
    @InTransaction
    HttpResponse<?> verify(@Body Map<String, Object> body) {
        VerifyEmail.Result verification = verificationService.verify(JsonBody.text(body, "token"));
        return switch (verification) {
            case VerifyEmail.Result.Verified verified ->
                    HttpResponse.ok(Map.of("status", "EMAIL_VERIFIED", "email", verified.email().value()));
            // one answer for all three: telling them apart would tell a stranger that a
            // verification for this address was once started
            case VerifyEmail.Result.TokenNotFound _, VerifyEmail.Result.TokenExpired _,
                 VerifyEmail.Result.UnreadableToken _ ->
                    HttpResponse.badRequest().body(Map.of("status", "INVALID_TOKEN"));
        };
    }
}
