package com.jrobertgardzinski;

import com.jrobertgardzinski.persistence.OutboxAppender;
import com.jrobertgardzinski.security.domain.vo.FactorType;
import com.jrobertgardzinski.security.usecase.mfa.CodeChannel;
import io.micronaut.context.annotation.Requires;
import io.micronaut.json.JsonMapper;
import jakarta.inject.Singleton;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Map;

/**
 * Production SMS {@link CodeChannel} (outside the {@code test} environment): the one-time MFA code
 * becomes a row on the transactional outbox, in the same transaction as the challenge it proves.
 * Outbox → Kafka {@code sms-requests} → {@link SmsRequestListener} → microservice-sms.
 *
 * <p>Until 2026-11-27 the code went to microservice-sms by HTTP from inside the sign-in's
 * transaction, before the challenge was even stored. A transaction retried on a version conflict
 * sent up to three texts, of which only the last code worked; a transaction that failed for good
 * left the user holding a code for a challenge that did not exist. Now the text leaves only after
 * the commit, once per stored challenge, like the e-mail code ({@link OutboxEmailCodeChannel}).
 */
@Singleton
@Requires(notEnv = "test")
@Requires(beans = DataSource.class)
final class OutboxSmsCodeChannel implements CodeChannel {

    static final String TOPIC = "sms-requests";

    private final OutboxAppender outbox;
    private final JsonMapper json;

    OutboxSmsCodeChannel(OutboxAppender outbox, JsonMapper json) {
        this.outbox = outbox;
        this.json = json;
    }

    @Override
    public FactorType servesFactor() {
        return FactorType.SMS_CODE;
    }

    @Override
    public void sendCode(String target, String code) {
        try {
            // rendered by the mapper, not concatenated: the number is free text no layer validates,
            // and a quote in it must stay inside "to" rather than end the field and start another
            outbox.append(TOPIC, target, json.writeValueAsString(Map.of(
                    "to", target,
                    "subject", "Sign-in code",
                    "body", "Your sign-in code is " + code)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
