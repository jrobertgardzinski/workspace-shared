package com.jrobertgardzinski;

import com.jrobertgardzinski.security.application.passwordreset.PasswordResetService;
import com.jrobertgardzinski.security.orchestration.passwordreset.RequestPasswordReset;
import com.jrobertgardzinski.security.usecase.passwordreset.ResetPassword;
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
 * HTTP entry points for the forgotten-password flow, driving the {@code RequestPasswordReset} and
 * {@code ResetPassword} use cases. Public (pre-login): {@code POST /reset-password/request} mails a
 * link, {@code POST /reset-password} sets a new password with the token from that link. The
 * request side is throttled per source (429 + Retry-After) — it mints tokens and sends mails, so
 * unthrottled it is a mail-bomb aimed at any address the caller types in.
 */
// controllers do blocking work (JDBC, the mail service's HTTP client) — keep it off the event loop
@ExecuteOn(TaskExecutors.BLOCKING)
@Controller("/reset-password")
class PasswordResetController {

    private final PasswordResetService passwordResetService;
    private final ClientIpResolver clientIpResolver;

    PasswordResetController(PasswordResetService passwordResetService, ClientIpResolver clientIpResolver) {
        this.passwordResetService = passwordResetService;
        this.clientIpResolver = clientIpResolver;
    }

    // no @InTransaction: RequestPasswordReset is an AllOrNothing, so the runner opens its transaction
    @Post(value = "/request", consumes = MediaType.APPLICATION_JSON, produces = MediaType.APPLICATION_JSON)
    HttpResponse<?> request(HttpRequest<?> httpRequest, @Body Map<String, Object> body) {
        RequestPasswordReset.Result result = passwordResetService.requestLink(
                JsonBody.text(body, "email"),
                clientIpResolver.resolve(httpRequest).value());
        return switch (result) {
            // One answer for all three, so that nobody can probe who is registered here. A
            // malformed address must be just as quiet: a different answer for it would be a
            // different answer for SOME inputs, and it used to be the loudest one of all — a 500
            // quoting the domain back at the caller.
            case RequestPasswordReset.Result.LinkSent _, RequestPasswordReset.Result.UserNotFound _,
                 RequestPasswordReset.Result.UnreadableEmail _ ->
                    HttpResponse.accepted().body(Map.of("status", "RESET_LINK_SENT"));
            case RequestPasswordReset.Result.Throttled throttled ->
                    HttpResponse.status(HttpStatus.TOO_MANY_REQUESTS)
                            .header("Retry-After", String.valueOf(throttled.retryAfterSeconds()))
                            .body(Map.of("error", "TOO_MANY_RESET_REQUESTS"));
            // what the edge has always said to input it cannot read; the resolver hands over an
            // address it built itself, so this is not expected to be reached
            case RequestPasswordReset.Result.UnreadableIpAddress _ ->
                    HttpResponse.badRequest(Map.of("status", "BAD_REQUEST"));
        };
    }

    @Post(consumes = MediaType.APPLICATION_JSON, produces = MediaType.APPLICATION_JSON)
    @InTransaction
    HttpResponse<?> reset(@Body Map<String, Object> body) {
        ResetPassword.Result result = passwordResetService.reset(
                JsonBody.text(body, "token"),
                JsonBody.text(body, "password"));
        return switch (result) {
            case ResetPassword.Result.PasswordReset reset ->
                    HttpResponse.ok(Map.of("status", "PASSWORD_RESET", "email", reset.email().value()));
            // the password half of what /register answers: one code per broken rule, valued by the
            // parameter in force for this very attempt
            case ResetPassword.Result.Rejected rejected ->
                    HttpResponse.unprocessableEntity().body(Map.of(
                            "passwordErrors",
                            SecurityController.passwordErrors(rejected.passwordErrors(), rejected.policy())));
            // one answer for all four: telling them apart would confirm to a stranger that the
            // address has, or had, an account
            case ResetPassword.Result.TokenNotFound _, ResetPassword.Result.TokenExpired _,
                 ResetPassword.Result.UserNotFound _, ResetPassword.Result.UnreadableToken _ ->
                    HttpResponse.badRequest().body(Map.of("status", "INVALID_TOKEN"));
        };
    }
}
