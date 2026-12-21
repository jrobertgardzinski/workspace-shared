package com.jrobertgardzinski;

import com.jrobertgardzinski.email.domain.DomainPart;
import com.jrobertgardzinski.email.domain.EmailError;
import com.jrobertgardzinski.email.config.EmailPolicy;
import com.jrobertgardzinski.password.domain.PasswordError;
import com.jrobertgardzinski.password.policy.PasswordPolicy;
import com.jrobertgardzinski.security.application.registration.RegistrationService;
import com.jrobertgardzinski.security.orchestration.registration.Register;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Post;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;

import java.util.List;
import java.util.Map;

/**
 * HTTP entry point for registration. It reads the request into plain strings, hands them to
 * {@link RegistrationService}, and renders the outcome; what a registration IS lives below it.
 * The HTTP contract:
 * <ul>
 *   <li>{@code Registered}        &rarr; 201 Created, {@code {"status": "CHECK_YOUR_MAILBOX"}};
 *       a verification link is e-mailed — sign-in stays blocked until the address is verified</li>
 *   <li>{@code Rejected}          &rarr; 422 Unprocessable Entity,
 *       {@code {"emailErrors": [{"CODE": parameter}], "passwordErrors": [{"CODE": parameter}]}} —
 *       both channels speak ONE shape: one code per broken rule, valued by the parameter in force
 *       for this very attempt ({@code {"MIN_LENGTH_NOT_MET": 12}},
 *       {@code {"NOT_A_COMPANY_DOMAIN": ["acme.com"]}}) or {@code true} where the rule has none.
 *       Both policies are configuration, so a bare code would leave the caller guessing what the
 *       minimum was, or which domains an employee may register from</li>
 *   <li>{@code EmailAlreadyTaken} &rarr; the same 201 and the same body as {@code Registered}
 *       (anti-enumeration: the wire never confirms an account exists). What differs is the mail,
 *       readable only by the address owner: a still-unverified account gets a fresh verification
 *       link (they probably lost the first one), a verified one gets a "you already have an
 *       account" notice.</li>
 * </ul>
 * 422 (not 400): the JSON is well-formed; the failure is semantic validation of the values.
 * Validation errors may reveal that an address is malformed, but never whether it is taken.
 */
// controllers do blocking work (JDBC, the mail service's HTTP client) — keep it off the event loop
@ExecuteOn(TaskExecutors.BLOCKING)
@Controller("/register")
public class SecurityController {

    /** The one body every non-rejected registration answers with — fresh or taken alike. */
    static final Map<String, Object> CHECK_YOUR_MAILBOX = Map.of("status", "CHECK_YOUR_MAILBOX");

    private final RegistrationService registrationService;
    private final ClientIpResolver clientIpResolver;
    private final EmailPolicy emailPolicy;

    public SecurityController(RegistrationService registrationService, ClientIpResolver clientIpResolver,
                              EmailPolicy emailPolicy) {
        this.registrationService = registrationService;
        this.clientIpResolver = clientIpResolver;
        this.emailPolicy = emailPolicy;
    }

    @Post(consumes = MediaType.APPLICATION_JSON, produces = MediaType.APPLICATION_JSON)
    public HttpResponse<Map<String, Object>> register(HttpRequest<?> request, @Body Map<String, String> body) {
        Register.Result result = registrationService.register(
                JsonBody.text(body, "email"),
                JsonBody.text(body, "password"),
                clientIpResolver.resolve(request).value());

        return switch (result) {
            // anti-enumeration: a taken address answers exactly like a fresh one
            case Register.Result.Registered _, Register.Result.EmailAlreadyTaken _ ->
                    HttpResponse.<Map<String, Object>>created(CHECK_YOUR_MAILBOX);
            // one shape for all three refusals: both channels always present, the one that passed
            // as an empty list, so a client renders them with one piece of code
            case Register.Result.EmailRejected rejected ->
                    rejected(
                            emailErrors(rejected.emailErrors(), emailPolicy),
                            List.of());
            case Register.Result.PasswordRejected rejected ->
                    rejected(
                            List.of(),
                            passwordErrors(rejected.passwordErrors(), rejected.policy()));
            case Register.Result.BothRejected rejected ->
                    rejected(
                            emailErrors(rejected.emailErrors(), emailPolicy),
                            passwordErrors(rejected.passwordErrors(), rejected.policy()));
            case Register.Result.Throttled throttled ->
                    HttpResponse.<Map<String, Object>>status(HttpStatus.TOO_MANY_REQUESTS)
                            .header("Retry-After", String.valueOf(throttled.retryAfterSeconds()))
                            .body(Refusal.alsoAsError("TOO_MANY_REGISTRATIONS"));
            // what the edge has always said to input it cannot read; the resolver hands over an
            // address it built itself, so this is not expected to be reached
            case Register.Result.UnreadableIpAddress _ ->
                    HttpResponse.<Map<String, Object>>badRequest().body(Map.of("status", "BAD_REQUEST"));
        };
    }

    private static HttpResponse<Map<String, Object>> rejected(
            List<Map<String, Object>> emailErrors, List<Map<String, Object>> passwordErrors) {
        return HttpResponse.<Map<String, Object>>status(HttpStatus.UNPROCESSABLE_ENTITY)
                .body(Map.of(
                        "emailErrors", emailErrors,
                        "passwordErrors", passwordErrors));
    }

    /**
     * The JSON shape of broken rules, one for both channels so a client renders them with one piece
     * of code: one entry per rule, keyed by its code and valued by its parameter
     * ({@code [{"MIN_LENGTH_NOT_MET": 12}]}).
     *
     * <p>One {@code {"CODE": parameter}} per rule the address broke. Only the company rule carries a
     * parameter: the domains an employee MAY register from are the hint the caller needs. The
     * blocked and disposable rules stay {@code true}: those lists are denylists, and enumerating
     * them would only tell an abuser which domains to try next.
     */
    static List<Map<String, Object>> emailErrors(List<EmailError> errors, EmailPolicy policy) {
        // exhaustive on purpose: a new rule does not compile until it says what parameter it carries
        return errors.stream().map(error -> Map.<String, Object>of(error.name(), switch (error) {
            case NOT_A_COMPANY_DOMAIN -> policy.companyDomains().values().stream()
                    .map(DomainPart::value).sorted().toList();
            case EMAIL_BLANK, EMAIL_FORMAT_INVALID, LOCAL_PART_EMPTY, LOCAL_PART_DOT_AT_EDGE,
                 LOCAL_PART_CONSECUTIVE_DOTS, DOMAIN_EMPTY, DOMAIN_MISSING_DOT,
                 RFC_FORMAT_INVALID, DOMAIN_BLOCKED, DISPOSABLE_DOMAIN -> Boolean.TRUE;
        })).toList();
    }

    /**
     * The same for a password, valued by the policy in force for this very attempt. Digit,
     * uppercase and lowercase say everything in their code already.
     */
    static List<Map<String, Object>> passwordErrors(List<PasswordError> errors, PasswordPolicy policy) {
        return errors.stream().map(error -> Map.<String, Object>of(error.name(), switch (error) {
            case MIN_LENGTH_NOT_MET -> policy.minLength().value();
            case SPECIAL_CHAR_REQUIRED -> policy.specialChars().value();
            case PASSWORD_BLANK, LOWERCASE_REQUIRED, UPPERCASE_REQUIRED, DIGIT_REQUIRED -> Boolean.TRUE;
        })).toList();
    }
}
