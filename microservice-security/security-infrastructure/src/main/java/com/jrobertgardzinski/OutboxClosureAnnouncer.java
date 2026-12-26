package com.jrobertgardzinski;

import com.jrobertgardzinski.closure.ClosureMessages;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.persistence.OutboxAppender;
import com.jrobertgardzinski.security.domain.vo.AccountClosure;
import com.jrobertgardzinski.security.usecase.account.ClosureAnnouncer;
import io.micronaut.json.JsonMapper;
import jakarta.inject.Singleton;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The saga's voice on the wire: the deletion fact for the content services and the two mails, all
 * three through the outbox, so each commits with the saga state it belongs to. The topics and the
 * shape of every message live here and nowhere else; the pacts hold them.
 */
@Singleton
class OutboxClosureAnnouncer implements ClosureAnnouncer {

    static final String FACTS_TOPIC = "security-events";
    static final String MAIL_TOPIC = "mail-requests";

    private final OutboxAppender outbox;
    private final JsonMapper json;

    OutboxClosureAnnouncer(OutboxAppender outbox, JsonMapper json) {
        this.outbox = outbox;
        this.json = json;
    }

    @Override
    public void announce(AccountClosure closure, UUID sagaId, Optional<UserId> leaver) {
        Email email = closure.target();
        Map<String, Object> fact = new LinkedHashMap<>(Map.of(
                "id", UUID.randomUUID().toString(),
                "sagaId", sagaId.toString(),
                "type", ClosureMessages.ACCOUNT_DELETION_REQUESTED,
                "email", email.value(),
                // the legal basis of the closure, and the only thing that tells the content
                // services whether the policy beside it may be honoured at all. Additive within
                // envelope version 1 (workspace ADR 0004); an older consumer that ignores it
                // simply behaves as every consumer did before, which is why the field is stated
                // ALWAYS rather than only for the interesting value
                "initiatedBy", closure.requestedBy().wire(),
                "version", 1));
        // the leaver by identity, beside the address: what the portal keys its rows on since the
        // cutover. Additive within version 1; absent only for an account this service cannot find
        leaver.ifPresent(id -> fact.put(ClosureMessages.Field.USER_ID, id.toString()));
        if (!closure.choices().rules().isEmpty()) {
            fact.put("policy", closure.choices().rules());
        }
        outbox.append(FACTS_TOPIC, email.value(), write(fact));
    }

    @Override
    public void accountGone(UUID portalCase, Email account) {
        appendAnswer(ClosureMessages.ACCOUNT_GONE, portalCase, account);
    }

    @Override
    public void accountStays(UUID portalCase, Email account) {
        appendAnswer(ClosureMessages.ACCOUNT_STAYS, portalCase, account);
    }

    /** Keyed like the fact, so one account's facts and answers keep their order; the address is not in the payload. */
    private void appendAnswer(String type, UUID portalCase, Email account) {
        outbox.append(FACTS_TOPIC, account.value(), write(Map.<String, Object>of(
                "id", UUID.randomUUID().toString(), "type", type,
                ClosureMessages.Field.CASE_ID, portalCase.toString(), "version", 1)));
    }

    @Override
    public void goodbye(Email to) {
        appendMail("ACCOUNT_DELETED", to.value());
    }

    @Override
    public void apology(Email to) {
        appendMail("ACCOUNT_DELETION_FAILED", to.value());
    }

    private void appendMail(String type, String to) {
        outbox.append(MAIL_TOPIC, to, write(Map.<String, Object>of(
                "id", UUID.randomUUID().toString(), "type", type, "to", to, "version", 1)));
    }

    private String write(Map<String, ?> payload) {
        try {
            return json.writeValueAsString(payload);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
